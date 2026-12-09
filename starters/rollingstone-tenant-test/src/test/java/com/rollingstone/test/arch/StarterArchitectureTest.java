package com.rollingstone.test.arch;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/** The security and tenant starters pass the same architecture rules as every service (FEDRAMP §5, §7; DEV-02). */
class StarterArchitectureTest {

    @Test
    void securityAndTenantStartersFollowTheRollingstoneRules() {
        JavaClasses classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(location -> !location.contains("/test-classes/"))
                .importPackages("com.rollingstone.security", "com.rollingstone.tenant");
        for (ArchRule rule : RollingstoneArchitectureRules.all()) {
            rule.allowEmptyShould(true).check(classes);
        }
    }
}
