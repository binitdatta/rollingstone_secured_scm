package com.rollingstone.policy;

import org.junit.jupiter.api.Test;

import com.rollingstone.test.arch.RollingstoneArchitectureRules;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;

/** The policy starter follows every Rollingstone architecture rule (FEDRAMP §5, §7; DEV-02 control 3). */
class PolicyArchitectureTest {

    @Test
    void policyStarterFollowsTheRollingstoneRules() {
        JavaClasses classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.rollingstone.policy");
        for (ArchRule rule : RollingstoneArchitectureRules.all()) {
            rule.allowEmptyShould(true).check(classes);
        }
    }
}
