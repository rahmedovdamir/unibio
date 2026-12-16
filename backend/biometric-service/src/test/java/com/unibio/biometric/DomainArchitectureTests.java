package com.unibio.biometric;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class DomainArchitectureTests {
    @Test void domainDoesNotDependOnFrameworksOrAdapters() {
        noClasses().that().resideInAPackage("com.unibio.biometric.domain..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "io.grpc..", "jakarta..",
                        "com.unibio.biometric.adapter..", "com.unibio.biometric.application..")
                .check(new ClassFileImporter().importPackages("com.unibio.biometric"));
    }
}
