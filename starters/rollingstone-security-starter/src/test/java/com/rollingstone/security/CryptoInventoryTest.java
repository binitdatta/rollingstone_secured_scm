package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.security.fips.RollingstoneFips;

/** FEDRAMP §7 "Inventory": the generated crypto inventory names the validated module and matches the runtime. */
class CryptoInventoryTest {

    @Test
    void inventoryNamesBcFips200UnderCertificate4743() throws Exception {
        RollingstoneFips.install();
        try (InputStream in = getClass().getResourceAsStream("/META-INF/rollingstone/crypto-inventory.json")) {
            assertThat(in).isNotNull();
            JsonNode inventory = JsonMapper.builder().build().readTree(in);
            JsonNode module = inventory.get("modules").get(0);
            assertThat(module.get("artifact").asString()).isEqualTo("org.bouncycastle:bc-fips");
            assertThat(module.get("version").asString()).isEqualTo("2.0.0");
            assertThat(module.get("cmvpCertificate").asString()).isEqualTo("4743");
            assertThat(module.get("interim").asBoolean()).isFalse();
            assertThat(module.get("version").asString()).startsWith(RollingstoneFips.providerVersion());
            assertThat(inventory.get("providerOrder").toString()).isEqualTo("[\"BCFIPS\",\"BCJSSE\",\"SUN\"]");
        }
    }
}
