package com.rollingstone.test.arch;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import com.rollingstone.test.arch.fixtures.bad.BadCache;
import com.rollingstone.test.arch.fixtures.bad.BadController;
import com.rollingstone.test.arch.fixtures.bad.BadDigest;
import com.rollingstone.test.arch.fixtures.bad.BadJdbc;
import com.rollingstone.test.arch.fixtures.bad.BadModifyingRepository;
import com.rollingstone.test.arch.fixtures.bad.BadNativeQuery;
import com.rollingstone.test.arch.fixtures.bad.BadPasswordHashing;
import com.rollingstone.test.arch.fixtures.bad.BadSqlAccessWithoutTenant;

/** Each architecture rule rejects its violating fixture and accepts the compliant ones. */
class RollingstoneArchitectureRulesTest {

    static final JavaClasses GOOD = new ClassFileImporter().importPackages("com.rollingstone.test.arch.fixtures.good");

    @Test
    void everyRulePassesOnCompliantCode() {
        for (ArchRule rule : RollingstoneArchitectureRules.all()) {
            assertThatCode(() -> rule.allowEmptyShould(true).check(GOOD)).as(rule.getDescription()).doesNotThrowAnyException();
        }
    }

    @Test
    void passwordEncoderRule() {
        violates(RollingstoneArchitectureRules.NO_NON_FIPS_PASSWORD_ENCODERS, BadPasswordHashing.class);
    }

    @Test
    void messageDigestRule() {
        violates(RollingstoneArchitectureRules.NO_DIRECT_MESSAGE_DIGEST, BadDigest.class);
    }

    @Test
    void preAuthorizeRule() {
        violates(RollingstoneArchitectureRules.HANDLERS_REQUIRE_PRE_AUTHORIZE, BadController.class);
    }

    @Test
    void unscopedSqlRule() {
        violates(RollingstoneArchitectureRules.UNSCOPED_SQL_ONLY_IN_TENANT_SCOPED_SQL_ACCESS, BadJdbc.class);
        violates(RollingstoneArchitectureRules.UNSCOPED_SQL_ONLY_IN_TENANT_SCOPED_SQL_ACCESS, BadNativeQuery.class);
    }

    @Test
    void modifyingAndNativeQueryRule() {
        violates(RollingstoneArchitectureRules.MODIFYING_AND_NATIVE_QUERIES_ONLY_IN_TENANT_SCOPED_SQL_ACCESS,
                BadModifyingRepository.class);
    }

    @Test
    void explicitTenantParameterRule() {
        violates(RollingstoneArchitectureRules.TENANT_SCOPED_SQL_METHODS_TAKE_THE_TENANT, BadSqlAccessWithoutTenant.class);
    }

    @Test
    void rawCacheRule() {
        violates(RollingstoneArchitectureRules.NO_RAW_CACHE_ACCESS, BadCache.class);
    }

    private static void violates(ArchRule rule, Class<?> fixture) {
        assertThatThrownBy(() -> rule.check(new ClassFileImporter().importClasses(fixture)))
                .as(rule.getDescription()).isInstanceOf(AssertionError.class)
                .hasMessageContaining(fixture.getSimpleName());
    }
}
