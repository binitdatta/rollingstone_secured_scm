package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/**
 * AC2 (no over-allocation), AC3 (idempotent reservations), AC4 (optimistic concurrency and compensation) and the
 * AC11 latency report. WMS §06 "Concurrency example", "Reservation"; §09 "Compensation"; §19 "Concurrency"; §22.
 */
class ReservationIT extends InventoryITBase {

    @Test
    void concurrentReservationsNeverExceedAvailability() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int run = 0; run < 500; run++) {
                String balanceId = receive("tenant-a", sku(), 1000);
                CountDownLatch start = new CountDownLatch(1);
                CompletableFuture<HttpResponse<String>> first = CompletableFuture.supplyAsync(() -> {
                    await(start);
                    return reserve("tenant-a", balanceId, 700, false);
                }, pool);
                CompletableFuture<HttpResponse<String>> second = CompletableFuture.supplyAsync(() -> {
                    await(start);
                    return reserve("tenant-a", balanceId, 500, false);
                }, pool);
                start.countDown();
                List<HttpResponse<String>> results = List.of(first.get(), second.get());
                long reserved = results.stream().filter(r -> r.statusCode() == 201)
                        .mapToLong(r -> json(r).get("reservedQuantity").asLong()).sum();
                assertThat(results).extracting(HttpResponse::statusCode).as("run " + run).containsExactlyInAnyOrder(201, 409);
                assertThat(reserved).as("run " + run).isIn(700L, 500L);
                long[] quantities = quantities(balanceId);
                assertThat(quantities[1]).as("run " + run).isEqualTo(reserved).isLessThanOrEqualTo(1000);
                assertThat(quantities[0] - quantities[1]).isGreaterThanOrEqualTo(0);
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    void partialReservationReservesWhatIsAvailableAndReportsTheShortfall() {
        String balanceId = receive("tenant-a", sku(), 1000);
        JsonNode first = json(reserve("tenant-a", balanceId, 700, true));
        HttpResponse<String> secondResponse = reserve("tenant-a", balanceId, 500, true);
        assertThat(secondResponse.statusCode()).isEqualTo(201);
        JsonNode second = json(secondResponse);
        assertThat(first.get("reservedQuantity").asLong()).isEqualTo(700);
        assertThat(second.get("reservedQuantity").asLong()).isEqualTo(300);
        assertThat(second.get("shortfall").asLong()).isEqualTo(200);
        assertThat(quantities(balanceId)).containsExactly(1000, 1000);
        assertThat(reserve("tenant-a", balanceId, 1, true).statusCode()).isEqualTo(409);
    }

    @Test
    void concurrentPartialReservationsTogetherReserveExactlyTheAvailableQuantity() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int run = 0; run < 100; run++) {
                String balanceId = receive("tenant-a", sku(), 1000);
                CountDownLatch start = new CountDownLatch(1);
                var a = CompletableFuture.supplyAsync(() -> { await(start); return reserve("tenant-a", balanceId, 700, true); }, pool);
                var b = CompletableFuture.supplyAsync(() -> { await(start); return reserve("tenant-a", balanceId, 500, true); }, pool);
                start.countDown();
                long total = json(a.get()).get("reservedQuantity").asLong() + json(b.get()).get("reservedQuantity").asLong();
                assertThat(total).as("run " + run).isEqualTo(1000);
                assertThat(quantities(balanceId)).containsExactly(1000, 1000);
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    void repeatingAReservationWithTheSameKeyReturnsTheOriginalResponse() {
        String balanceId = receive("tenant-a", sku(), 100);
        String idempotencyKey = key();
        var body = reservation(balanceId, 40, false);
        HttpResponse<String> first = post("/v1/inventory/reservations", serviceToken("tenant-a", WAVE), idempotencyKey, body);
        HttpResponse<String> replay = post("/v1/inventory/reservations", serviceToken("tenant-a", WAVE), idempotencyKey, body);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(replay.headers().firstValue("ETag")).isEqualTo(first.headers().firstValue("ETag"));
        assertThat(count("SELECT COUNT(*) FROM reservation WHERE balance_id = ?", balanceId)).isEqualTo(1);
        assertThat(quantities(balanceId)).containsExactly(100, 40);

        HttpResponse<String> different = post("/v1/inventory/reservations", serviceToken("tenant-a", WAVE),
                idempotencyKey, reservation(balanceId, 41, false));
        assertThat(different.statusCode()).isEqualTo(409);
        assertThat(count("SELECT COUNT(*) FROM reservation WHERE balance_id = ?", balanceId)).isEqualTo(1);
    }

    @Test
    void concurrentRequestsWithTheSameKeyCreateOneReservation() throws Exception {
        String balanceId = receive("tenant-a", sku(), 100);
        String idempotencyKey = key();
        var body = reservation(balanceId, 10, false);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(CompletableFuture.supplyAsync(() -> post("/v1/inventory/reservations",
                        serviceToken("tenant-a", WAVE), idempotencyKey, body), pool));
            }
            for (CompletableFuture<HttpResponse<String>> call : calls) {
                assertThat(call.get().statusCode()).isIn(201, 409);
            }
        }
        finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM reservation WHERE balance_id = ?", balanceId)).isEqualTo(1);
        assertThat(quantities(balanceId)).containsExactly(100, 10);
    }

    @Test
    void releaseNeedsTheCurrentEtagRestoresAvailabilityAndIsIdempotent() {
        String balanceId = receive("tenant-a", sku(), 100);
        HttpResponse<String> created = reserve("tenant-a", balanceId, 60, false);
        String id = json(created).get("id").asString();
        String etag = created.headers().firstValue("ETag").orElseThrow();
        String token = serviceToken("tenant-a", WAVE);

        HttpResponse<String> read = get("/v1/inventory/reservations/" + id, serviceToken("tenant-a", WAVE));
        assertThat(read.headers().firstValue("ETag")).contains(etag);

        assertThat(post("/v1/inventory/reservations/" + id + "/release", token, key(), null).statusCode()).isEqualTo(428);
        assertThat(post("/v1/inventory/reservations/" + id + "/release", token, key(), null, "If-Match", "\"v999\"")
                .statusCode()).isEqualTo(412);
        assertThat(quantities(balanceId)).containsExactly(100, 60);

        HttpResponse<String> released = post("/v1/inventory/reservations/" + id + "/release", token, key(), null,
                "If-Match", etag);
        assertThat(released.statusCode()).as(released.body()).isEqualTo(200);
        assertThat(json(released).get("status").asString()).isEqualTo("RELEASED");
        assertThat(quantities(balanceId)).containsExactly(100, 0);

        String newEtag = released.headers().firstValue("ETag").orElseThrow();
        assertThat(post("/v1/inventory/reservations/" + id + "/release", token, key(), null, "If-Match", etag)
                .statusCode()).isEqualTo(412);
        HttpResponse<String> again = post("/v1/inventory/reservations/" + id + "/release", token, key(), null,
                "If-Match", newEtag);
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(json(again).get("version").asLong()).isEqualTo(json(released).get("version").asLong());
        assertThat(quantities(balanceId)).containsExactly(100, 0);
    }

    /** AC11: reported in Phase 2 (becomes a gate in Phase 3). Profile: 4 concurrent clients, 400 reservations. */
    @Test
    void reportReservationLatency() throws Exception {
        String balanceId = receive("tenant-a", sku(), 1_000_000);
        for (int i = 0; i < 20; i++) {
            reserve("tenant-a", balanceId, 1, false); // warm-up
        }
        List<Long> latencies = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<Void>> calls = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                calls.add(CompletableFuture.runAsync(() -> {
                    long started = System.nanoTime();
                    HttpResponse<String> response = reserve("tenant-a", balanceId, 1, false);
                    latencies.add((System.nanoTime() - started) / 1_000_000);
                    assertThat(response.statusCode()).isEqualTo(201);
                }, pool));
            }
            CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).get();
        }
        finally {
            pool.shutdownNow();
        }
        List<Long> sorted = new ArrayList<>(latencies);
        Collections.sort(sorted);
        long p50 = sorted.get(sorted.size() / 2);
        long p95 = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
        String report = "AC11 reservation latency (4 concurrent clients, " + sorted.size() + " requests, CI profile):"
                + " p50=" + p50 + " ms, p95=" + p95 + " ms, max=" + sorted.get(sorted.size() - 1)
                + " ms; target p95 < 500 ms (gate from Phase 3)";
        System.out.println(report);
        Files.writeString(Path.of("target", "ac11-latency.txt"), report + System.lineSeparator());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
