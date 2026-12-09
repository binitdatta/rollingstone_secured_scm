package com.rollingstone.inventory;

import org.junit.jupiter.api.Test;

import com.rollingstone.test.arch.RollingstoneArchitectureRules;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;

/**
 * AC6: the service passes every Rollingstone architecture rule: no non-FIPS password encoders, no direct
 * MessageDigest, @PreAuthorize on every handler, unscoped SQL only in @TenantScopedSqlAccess classes whose public
 * methods take the tenant, no raw cache access. FEDRAMP §5, §7; DEV-02 control 3.
 */
class InventoryArchitectureTest {

    @Test
    void theInventoryServiceFollowsTheRollingstoneRules() {
        JavaClasses classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(location -> !location.contains("/test-classes/"))
                .importPackages("com.rollingstone.inventory");
        for (ArchRule rule : RollingstoneArchitectureRules.all()) {
            rule.check(classes);
        }
    }
}
