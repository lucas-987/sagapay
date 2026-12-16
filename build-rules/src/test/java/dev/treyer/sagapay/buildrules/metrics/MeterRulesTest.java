package dev.treyer.sagapay.buildrules.metrics;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

class MeterRulesTest {

    private static final String FIXTURE_PACKAGE = "dev.treyer.sagapay.buildrules.metrics.fixtures";

    private static final JavaClasses FIXTURES = new ClassFileImporter().importPackages(FIXTURE_PACKAGE);

    @Test
    void refusesAMeterLibraryInTheDomainAndTheApplicationOnly() {
        Set<String> refused = new TreeSet<>();

        MeterRules.coreDependsOnNoMeterLibrary(FIXTURE_PACKAGE)
                .evaluate(FIXTURES)
                .handleViolations((Collection<Dependency> dependencies, String message) -> dependencies.forEach(
                        dependency -> refused.add(dependency.getOriginClass().getSimpleName())));

        assertThat(refused).containsExactly("AccountService", "AccountTally");
    }
}
