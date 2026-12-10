package com.rollingstone.test.broker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.test.containers.RepositoryRoot;

/**
 * The broker topology file follows ADR-0005, checked without a broker:
 * <ul>
 * <li>every publishing context has its exchange, its retained stream bound with {@code #}, and its own service user;</li>
 * <li>transactional streams keep 7 days; reference-data streams have no age limit (ADR-0005 §3, Phase 3a D1);</li>
 * <li>no service user may configure anything, and each may write only to its own exchange and the audit exchange;</li>
 * <li>quorum consumer queues dead-letter, with a delivery limit and a single active consumer.</li>
 * </ul>
 *
 * <p>Implements: ADR-0005 §3, §5; DEV-08, DEV-13; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1.
 */
class BrokerTemplateTest {

    static final Map<String, Boolean> CONTEXTS_REFERENCE_DATA = Map.of("inventory", false, "tenant", true,
            "access", true, "facility", true, "masterdata", true);

    final JsonNode definitions = read();

    @Test
    void everyContextHasItsExchangeStreamBindingAndUser() {
        CONTEXTS_REFERENCE_DATA.forEach((context, referenceData) -> {
            String exchange = "rollingstone." + context + ".events";
            assertThat(find("exchanges", exchange).get("type").asString()).as(exchange).isEqualTo("topic");
            JsonNode stream = find("queues", exchange + ".stream");
            assertThat(stream.get("arguments").get("x-queue-type").asString()).isEqualTo("stream");
            if (referenceData) {
                assertThat(stream.get("arguments").has("x-max-age")).as(context + " keeps reference data").isFalse();
            }
            else {
                assertThat(stream.get("arguments").get("x-max-age").asString()).isEqualTo("7D");
            }
            assertThat(bindings()).anyMatch(binding -> binding.get("source").asString().equals(exchange)
                    && binding.get("destination").asString().equals(exchange + ".stream")
                    && binding.get("routing_key").asString().equals("#"));
            find("users", "rollingstone-" + context + "-service");
        });
    }

    @Test
    void serviceUsersConfigureNothingAndWriteOnlyTheirOwnExchanges() {
        for (JsonNode permission : definitions.get("permissions")) {
            String user = permission.get("user").asString();
            if (user.equals("rollingstone-broker-admin")) {
                continue;
            }
            String context = user.replaceFirst("^rollingstone-", "").replaceFirst("-service$", "");
            assertThat(permission.get("configure").asString()).as(user).isEqualTo("^$");
            String expectedWrite = permission.get("vhost").asString().equals("rollingstone-audit")
                    ? "^rollingstone\\.audit$" : "^rollingstone\\." + context + "\\.events$";
            assertThat(permission.get("write").asString()).as(user).isEqualTo(expectedWrite);
        }
    }

    @Test
    void consumerQueuesDeadLetterWithALimitAndOneActiveConsumer() {
        for (JsonNode queue : definitions.get("queues")) {
            String name = queue.get("name").asString();
            JsonNode arguments = queue.get("arguments");
            boolean consumerQueue = name.matches("rollingstone\\.[a-z-]+\\.events\\.[a-z-]+")
                    && !name.endsWith(".stream");
            if (consumerQueue) {
                assertThat(arguments.get("x-queue-type").asString()).as(name).isEqualTo("quorum");
                assertThat(arguments.get("x-single-active-consumer").asBoolean()).as(name).isTrue();
                assertThat(arguments.has("x-delivery-limit")).as(name).isTrue();
                assertThat(arguments.get("x-dead-letter-strategy").asString()).as(name).isEqualTo("at-least-once");
            }
        }
    }

    private JsonNode find(String kind, String name) {
        for (JsonNode node : definitions.get(kind)) {
            if (node.get("name").asString().equals(name)) {
                return node;
            }
        }
        throw new AssertionError("No " + kind + " entry named " + name);
    }

    private List<JsonNode> bindings() {
        List<JsonNode> all = new ArrayList<>();
        definitions.get("bindings").forEach(all::add);
        return all;
    }

    private static JsonNode read() {
        try {
            return new JsonMapper().readTree(Files.readString(RepositoryRoot.resolve("infra/rabbitmq/definitions.json.tmpl")));
        }
        catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
