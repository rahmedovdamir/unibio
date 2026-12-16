package com.unibio.attendance;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class DomainArchitectureTests {
    @Test void domainDoesNotDependOnFrameworksOrAdapters() {
        noClasses().that().resideInAPackage("com.unibio.attendance.domain..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "io.grpc..", "jakarta..",
                        "com.unibio.attendance.adapter..", "com.unibio.attendance.application..")
                .check(new ClassFileImporter().importPackages("com.unibio.attendance"));
    }
}
