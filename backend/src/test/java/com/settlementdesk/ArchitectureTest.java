package com.settlementdesk;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

class ArchitectureTest {
    private static final JavaClasses APPLICATION = new ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.settlementdesk");

    @Test
    void moduleDependenciesHaveNoCycles() {
        slices().matching("com.settlementdesk.(*)..")
            .should().beFreeOfCycles().check(APPLICATION);
    }

    @Test
    void applicationModulesDoNotDependOnTransportPackages() {
        noClasses().that().resideInAnyPackage("com.settlementdesk.ingestion..", "com.settlementdesk.reconciliation..", "com.settlementdesk.batch..", "com.settlementdesk.security..")
            .should().dependOnClassesThat().resideInAPackage("com.settlementdesk.web..")
            .check(APPLICATION);
    }

    @Test
    void ingestionDoesNotDependOnItsConsumers() {
        noClasses().that().resideInAPackage("com.settlementdesk.ingestion..")
            .should().dependOnClassesThat().resideInAnyPackage("com.settlementdesk.reconciliation..", "com.settlementdesk.batch..")
            .check(APPLICATION);
    }
}
