package com.rollingstone.messaging;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;

import com.rollingstone.test.arch.RollingstoneArchitectureRules;

/** The messaging starter passes the same architecture rules as every service (FEDRAMP §5, §7; DEV-02). */
class MessagingArchitectureTest {

    @Test
    void messagingStarterFollowsTheRollingstoneRules() {
        JavaClasses classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.rollingstone.messaging");
        for (ArchRule rule : RollingstoneArchitectureRules.all()) {
            rule.allowEmptyShould(true).check(classes);
        }
    }
}
