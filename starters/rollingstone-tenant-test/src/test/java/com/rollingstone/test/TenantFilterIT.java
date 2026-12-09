package com.rollingstone.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rollingstone.tenant.MissingTenantContextException;
import com.rollingstone.tenant.TenantResourceNotFoundException;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.crosstenant.AsTenant;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;
import com.rollingstone.test.fixtureapp.FixtureApplication;
import com.rollingstone.test.fixtureapp.Widget;
import com.rollingstone.test.fixtureapp.WidgetController;
import com.rollingstone.test.fixtureapp.WidgetRepository;
import com.rollingstone.test.logscan.LogLeakCheckExtension;

/**
 * DEV-02 controls 1, 2 and 5 against real MySQL 8.4 over TLS, with the test JVM in BC-FIPS approved-only mode.
 * Also establishes whether Hibernate's {@code @TenantId} filter covers primary-key loads (plan §2.2).
 */
@SpringBootTest(classes = FixtureApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
class TenantFilterIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        RollingstoneMySql.Credentials owner = RollingstoneMySql.provisionSchemaOwner("rollingstone_fixture", "rs_fixture");
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_fixture"));
        registry.add("spring.datasource.username", owner::username);
        registry.add("spring.datasource.password", owner::password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add("rollingstone.security.audience", () -> "rollingstone-fixture-service");
        registry.add("management.server.port", () -> "0");
    }

    @Autowired
    WidgetRepository widgets;

    @Autowired
    WidgetController controller;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApplicationContext context;

    @CrossTenantTest(repositories = WidgetRepository.class)
    void repositoryNeverReturnsAnotherTenantsRows() {
        Widget saved = AsTenant.call("tenant-a", () -> widgets.save(new Widget("alpha-widget")));
        AsTenant.run("tenant-b", () -> {
            assertThat(widgets.findAll()).isEmpty();
            assertThat(widgets.count()).isZero();
            assertThat(widgets.findByName("alpha-widget")).isEmpty();
            assertThat(widgets.findByPrefix("alpha")).isEmpty();
            assertThat(widgets.existsById(saved.getId())).isFalse();
        });
        AsTenant.run("tenant-a", () -> assertThat(widgets.findByName("alpha-widget")).hasSize(1));
    }

    /** Plan §2.2: does the @TenantId filter also cover primary-key loads? Result recorded in ADR-0002. */
    @Test
    void primaryKeyLoadsAreFilteredByTenant() {
        Widget saved = AsTenant.call("tenant-a", () -> widgets.save(new Widget("pk-widget")));
        Optional<Widget> loadedByOtherTenant = AsTenant.call("tenant-b", () -> widgets.findById(saved.getId()));
        assertThat(loadedByOtherTenant).isEmpty();
    }

    @CrossTenantTest(endpoints = "GET /v1/widgets/{id}")
    void endpointReportsCrossTenantAccessAsNotFound() {
        Widget saved = AsTenant.call("tenant-a", () -> widgets.save(new Widget("endpoint-widget")));
        assertThatThrownBy(() -> AsTenant.call("tenant-b", () -> controller.name(saved.getId())))
                .isInstanceOf(TenantResourceNotFoundException.class);
        assertThat(AsTenant.call("tenant-a", () -> controller.name(saved.getId()))).isEqualTo("endpoint-widget");
    }

    @Test
    void tenantIdIsWrittenByHibernateFromTheValidatedToken() {
        Widget saved = AsTenant.call("tenant-b", () -> widgets.save(new Widget("owned-widget")));
        assertThat(jdbc.queryForObject("select tenant_id from widget where id = ?", String.class, saved.getId()))
                .isEqualTo("tenant-b");
        assertThat(saved.getTenantId()).isEqualTo("tenant-b");
    }

    @Test
    void repositoryAccessWithoutATenantFailsClosed() {
        assertThatThrownBy(() -> widgets.findAll()).hasRootCauseInstanceOf(MissingTenantContextException.class);
    }

    @Test
    void mysqlConnectionsUseApprovedTls() {
        Map<String, Object> version = jdbc.queryForMap("SHOW SESSION STATUS LIKE 'Ssl_version'");
        Map<String, Object> cipher = jdbc.queryForMap("SHOW SESSION STATUS LIKE 'Ssl_cipher'");
        assertThat(version.get("Value")).isIn("TLSv1.3", "TLSv1.2");
        assertThat(cipher.get("Value")).isIn(Set.of("TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384",
                "ECDHE-RSA-AES128-GCM-SHA256", "ECDHE-RSA-AES256-GCM-SHA384", "ECDHE-ECDSA-AES128-GCM-SHA256",
                "ECDHE-ECDSA-AES256-GCM-SHA384"));
    }

    @Test
    void coverageGatePassesWhenEveryEndpointAndRepositoryHasACrossTenantTest() {
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.test.fixtureapp", "com.rollingstone.test");
    }

    @Test
    void coverageGateReportsMissingCoverage() {
        CrossTenantCoverage.Report report = CrossTenantCoverage.analyze(context, "com.rollingstone.test.fixtureapp",
                "com.rollingstone.test.nothing.here");
        assertThat(report.missing()).contains("GET /v1/widgets/{id}",
                "repository " + WidgetRepository.class.getName());
        assertThatThrownBy(() -> CrossTenantCoverage.assertComplete(context, "com.rollingstone.test.fixtureapp",
                "com.rollingstone.test.nothing.here")).hasMessageContaining("DEV-02 control 5");
    }
}
