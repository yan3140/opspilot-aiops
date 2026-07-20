package com.opspilot.support;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

/** 保护项目统一使用 MyBatis/MyBatis-Plus，避免后续模块重新混入 JPA。 */
class PersistenceArchitectureTest {

    @Test
    void productionCodeMustNotDependOnJpa() {
        var productionClasses = new ClassFileImporter().importPackages("com.opspilot");

        noClasses()
            .should().dependOnClassesThat().resideInAnyPackage(
                "jakarta.persistence..",
                "org.hibernate..",
                "org.springframework.data.jpa.."
            )
            .check(productionClasses);
    }
}
