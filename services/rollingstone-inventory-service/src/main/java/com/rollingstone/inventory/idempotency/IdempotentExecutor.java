package com.rollingstone.inventory.idempotency;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HexFormat;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.inventory.domain.InventoryProblems;
import com.rollingstone.security.fips.FipsDigests;
import com.rollingstone.tenant.TenantContext;
import com.rollingstone.tenant.TenantKey;

/**
 * Runs a POST exactly once per (tenant, operation, Idempotency-Key). The key is claimed, the change made and the
 * response stored in one transaction; a repeat with the same payload returns the stored response unchanged, and a
 * repeat with a different payload is a 409. The request hash is SHA-256 on BC-FIPS.
 *
 * <p>Implements: WMS §06 "Reservation" (idempotency key), §19 "Request controls"; §22 "no duplicate movement
 * posting"; FEDRAMP §7.
 */
@Component
public class IdempotentExecutor {

    static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");

    /** The response to store and return. */
    public record Response(HttpStatus status, Object body, String etag) {
    }

    private final IdempotencyStore store;
    private final TransactionTemplate transaction;
    private final JsonMapper json;
    private final Clock clock;

    public IdempotentExecutor(IdempotencyStore store, PlatformTransactionManager transactionManager, JsonMapper json,
            Clock clock) {
        this.store = store;
        this.transaction = new TransactionTemplate(transactionManager);
        this.json = json;
        this.clock = clock;
    }

    public ResponseEntity<String> execute(String operation, String idempotencyKey, Object request,
            Supplier<Response> action) {
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw InventoryProblems.idempotencyKeyRequired();
        }
        TenantKey tenant = TenantContext.require();
        String hash = HexFormat.of().formatHex(FipsDigests.sha256(
                (operation + "\n" + json.writeValueAsString(request)).getBytes(StandardCharsets.UTF_8)));
        try {
            IdempotencyStore.Record stored = transaction.execute(status -> {
                store.claim(tenant, operation, idempotencyKey, hash, clock.instant());
                Response response = action.get();
                String body = json.writeValueAsString(response.body());
                store.complete(tenant, operation, idempotencyKey, response.status().value(), body, response.etag());
                return new IdempotencyStore.Record(hash, response.status().value(), body, response.etag());
            });
            return toResponse(stored);
        }
        catch (DuplicateKeyException duplicate) {
            IdempotencyStore.Record existing = store.find(tenant, operation, idempotencyKey)
                    .orElseThrow(() -> duplicate);
            if (!existing.requestHash().equals(hash) || !existing.completed()) {
                throw InventoryProblems.idempotencyKeyReused();
            }
            return toResponse(existing);
        }
    }

    private static ResponseEntity<String> toResponse(IdempotencyStore.Record record) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(record.status()).contentType(MediaType.APPLICATION_JSON);
        if (record.etag() != null) {
            builder.eTag(record.etag());
        }
        return builder.body(record.body());
    }
}
