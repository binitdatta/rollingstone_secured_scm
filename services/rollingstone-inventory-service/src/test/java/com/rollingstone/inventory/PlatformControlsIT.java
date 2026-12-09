package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.security.Security;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Set;

import org.bouncycastle.crypto.CryptoServicesRegistrar;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import com.rollingstone.test.containers.RollingstoneMySql;

/**
 * AC9 (BC-FIPS approved-only, TLS to MySQL with an approved suite, a crypto-inventory entry) and AC10 (the runtime
 * user has DML on its own schema only; schema changes need the separate migration user). FEDRAMP §7, §9;
 * DEV-01; DEV-02 control 4.
 */
class PlatformControlsIT extends InventoryITBase {

    @Test
    void theServiceRunsOnBcFipsInApprovedOnlyMode() {
        assertThat(CryptoServicesRegistrar.isInApprovedOnlyMode()).isTrue();
        assertThat(Security.getProviders()[0].getName()).isEqualTo("BCFIPS");
    }

    @Test
    void theDatabaseConnectionUsesTlsWithAnApprovedSuite() {
        Map<String, Object> version = jdbc.sql("SHOW SESSION STATUS LIKE 'Ssl_version'").query().singleRow();
        Map<String, Object> cipher = jdbc.sql("SHOW SESSION STATUS LIKE 'Ssl_cipher'").query().singleRow();
        assertThat(version.get("Value")).isIn("TLSv1.3", "TLSv1.2");
        assertThat(cipher.get("Value")).isIn(Set.of("TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384",
                "ECDHE-RSA-AES128-GCM-SHA256", "ECDHE-RSA-AES256-GCM-SHA384", "ECDHE-ECDSA-AES128-GCM-SHA256",
                "ECDHE-ECDSA-AES256-GCM-SHA384"));
    }

    @Test
    void theCryptoInventoryHasAnEntryForThisService() throws Exception {
        try (InputStream in = getClass().getResourceAsStream(
                "/META-INF/rollingstone/crypto-inventory-rollingstone-inventory-service.json")) {
            assertThat(in).isNotNull();
            JsonNode entry = JSON.readTree(in);
            assertThat(entry.get("component").asString()).isEqualTo("rollingstone-inventory-service");
            assertThat(entry.get("module").asString()).contains("2.0.0").contains("4743");
            assertThat(entry.get("uses")).isNotEmpty();
        }
    }

    @Test
    void theRuntimeUserCannotChangeTheSchemaOrReadOtherSchemas() throws Exception {
        try (Connection connection = RollingstoneMySql.connectionAs("rollingstone_inventory", "rs_inventory_app",
                DB.get("INVENTORY_APP_PASSWORD")); Statement statement = connection.createStatement()) {
            assertDenied(statement, "CREATE TABLE rogue (id INT)");
            assertDenied(statement, "DROP TABLE inventory_transaction");
            assertDenied(statement, "ALTER TABLE inventory_balance ADD COLUMN rogue INT");
            assertDenied(statement, "SELECT COUNT(*) FROM keycloak.REALM");
            assertDenied(statement, "SELECT COUNT(*) FROM mysql.user");
            assertDenied(statement, "CREATE USER rogue IDENTIFIED BY 'not-a-real-secret-x1'");
            statement.executeQuery("SELECT COUNT(*) FROM inventory_balance").close();
        }
    }

    /** AC10: the service is its own Keycloak audience (a bearer-only client); workload tokens name it in aud. */
    @Test
    void workloadTokensNameThisServiceAsTheirAudience() {
        String token = serviceToken("tenant-a", WAVE);
        JsonNode claims = JSON.readTree(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        JsonNode audience = claims.get("aud");
        String audiences = audience.isArray() ? audience.toString() : audience.asString();
        assertThat(audiences).contains("rollingstone-inventory-service");
        assertThat(claims.get("azp").asString()).isEqualTo(WAVE);
    }

    @Test
    void theRuntimeUserMustUseTls() {
        String plain = RollingstoneMySql.jdbcUrl("rollingstone_inventory").replace("sslMode=REQUIRED", "sslMode=DISABLED");
        assertThatThrownBy(() -> java.sql.DriverManager.getConnection(plain, "rs_inventory_app",
                DB.get("INVENTORY_APP_PASSWORD")).close()).isInstanceOf(SQLException.class);
    }

    @Test
    void healthIsReportedOnTheManagementPortOnly() {
        assertThat(management("/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health", null).statusCode()).isIn(401, 404);
    }

    private static void assertDenied(Statement statement, String sql) {
        assertThatThrownBy(() -> statement.execute(sql)).as(sql).isInstanceOf(SQLException.class)
                .hasMessageContaining("denied");
    }
}
