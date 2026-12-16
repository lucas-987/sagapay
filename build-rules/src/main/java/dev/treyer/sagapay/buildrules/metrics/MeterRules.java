package dev.treyer.sagapay.buildrules.metrics;

import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** The rules of the meters, shared by every service. */
public final class MeterRules {

    private MeterRules() {}

    /**
     * The domain and the application say what happened through an outbound port: how it is counted
     * is the business of an adapter. The whole library is refused, not only its registry, since a
     * meter or an annotation of it ties the core to it just as much.
     */
    public static ArchRule coreDependsOnNoMeterLibrary(String basePackage) {
        return noClasses()
                .that()
                .resideInAnyPackage(basePackage + ".domain..", basePackage + ".application..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("io.micrometer..");
    }
}
