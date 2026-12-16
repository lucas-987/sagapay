package dev.treyer.sagapay.buildrules.metrics;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import dev.treyer.sagapay.buildrules.naming.Vocabulary;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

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

    private static final Vocabulary VOCABULARY = new Vocabulary(
            List.of("Account", "Money"),
            List.of(),
            List.of("get"),
            List.of("is"),
            List.of("require"),
            List.of("save"),
            List.of("newInstance"),
            List.of("toString"),
            List.of("Posted"),
            List.of("outbox"));

    private final MeterRegistry registry = new SimpleMeterRegistry();

    private List<String> listBreaches(Map<String, ExpectedMeter> expected) {
        return MeterRules.listRegistryBreaches(registry, VOCABULARY, expected);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"account.registered", "account.items.registered", "money.moved2", "outbox.quarantined.keys"})
    void acceptsAMeterNamedAfterABusinessTermOrAMechanism(String name) {
        registry.counter(name);

        assertThat(listBreaches(Map.of(name, ExpectedMeter.withoutUnit()))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"account.Registered", "account..registered", "account.registered.", "account.2fa"})
    void refusesANameThatIsNotLowercaseWordsSeparatedByDots(String name) {
        Counter.builder(name).register(registry);

        assertThat(listBreaches(Map.of(name, ExpectedMeter.withoutUnit())))
                .containsExactly(name + ": is not lowercase words separated by dots");
    }

    @Test
    void readsANameJoinedByUnderscoresAsASingleWord() {
        registry.counter("account_registered");

        assertThat(listBreaches(Map.of("account_registered", ExpectedMeter.withoutUnit())))
                .containsExactly(
                        "account_registered: is not lowercase words separated by dots",
                        "account_registered: starts with neither a business term nor a listed mechanism");
    }

    @ParameterizedTest
    @ValueSource(strings = {"saga.window.shortened", "accounts.registered", "kafka.lag"})
    void refusesANameThatStartsWithNoBusinessTermNorMechanism(String name) {
        registry.counter(name);

        assertThat(listBreaches(Map.of(name, ExpectedMeter.withoutUnit())))
                .containsExactly(name + ": starts with neither a business term nor a listed mechanism");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "account.lock.seconds, seconds",
        "account.lock.ms, ms",
        "account.export.bytes, bytes",
        "account.fill.ratio, ratio"
    })
    void refusesAUnitWrittenInAName(String name, String unit) {
        registry.counter(name);

        assertThat(listBreaches(Map.of(name, ExpectedMeter.withoutUnit())))
                .containsExactly(name + ": writes the unit " + unit + " in its name");
    }

    @Test
    void refusesTheDeclaredUnitWrittenInAName() {
        Gauge.builder("account.pending.rows", () -> 0).baseUnit("rows").register(registry);

        assertThat(listBreaches(Map.of("account.pending.rows", ExpectedMeter.measuredIn("rows"))))
                .containsExactly("account.pending.rows: writes the unit rows in its name");
    }

    @Test
    void refusesAMeterAbsentFromTheTable() {
        registry.counter("account.registered");

        assertThat(listBreaches(Map.of()))
                .containsExactly("account.registered: is not in the table of expected meters");
    }

    @Test
    void refusesAMeterOfTheTableThatIsNotRegistered() {
        assertThat(listBreaches(Map.of("account.registered", ExpectedMeter.withoutUnit())))
                .containsExactly("account.registered: is expected but no registered class declares it");
    }

    @Test
    void refusesAMissingUnit() {
        Gauge.builder("outbox.age", () -> 0).register(registry);

        assertThat(listBreaches(Map.of("outbox.age", ExpectedMeter.measuredIn("seconds"))))
                .containsExactly("outbox.age: has the base unit none, expected seconds");
    }

    @Test
    void refusesAUnitTheTableDoesNotGive() {
        Gauge.builder("outbox.age", () -> 0).baseUnit("minutes").register(registry);

        assertThat(listBreaches(Map.of("outbox.age", ExpectedMeter.withoutUnit())))
                .containsExactly("outbox.age: has the base unit minutes, expected none");
    }

    @Test
    void acceptsAMeterCarryingSomeOfItsAllowedTags() {
        registry.counter("account.registered", "outcome", "rejected");

        assertThat(listBreaches(Map.of("account.registered", ExpectedMeter.withoutUnit("outcome", "reason"))))
                .isEmpty();
    }

    @Test
    void reportsAnUnlistedTagOnceForAllTheSeriesOfAMeter() {
        registry.counter("account.registered", "account_id", "1");
        registry.counter("account.registered", "account_id", "2");

        assertThat(listBreaches(Map.of("account.registered", ExpectedMeter.withoutUnit())))
                .containsExactly(
                        "account.registered: has the tag account_id, which its table entry does not allow",
                        "account.registered: has the tag account_id, which is not lowercase words separated by dots");
    }

    @Test
    void refusesAnAllowedTagThatIsNotLowercaseWordsSeparatedByDots() {
        registry.counter("account.registered", "account_kind", "savings");

        assertThat(listBreaches(Map.of("account.registered", ExpectedMeter.withoutUnit("account_kind"))))
                .containsExactly(
                        "account.registered: has the tag account_kind, which is not lowercase words separated by dots");
    }

    @Test
    void judgesTheTagsOfEverySeriesOfAMeter() {
        registry.counter("account.registered", "user", "1");
        registry.counter("account.registered", "handle", "2");

        // The registry gives the series of a meter in no fixed order.
        assertThat(listBreaches(Map.of("account.registered", ExpectedMeter.withoutUnit())))
                .containsExactlyInAnyOrder(
                        "account.registered: has the tag user, which its table entry does not allow",
                        "account.registered: has the tag handle, which its table entry does not allow");
    }

    @Test
    void judgesTheBaseUnitOfEverySeriesOfAMeter() {
        Gauge.builder("outbox.age", () -> 0)
                .tag("outcome", "posted")
                .baseUnit("minutes")
                .register(registry);
        Gauge.builder("outbox.age", () -> 0).tag("outcome", "failed").register(registry);

        // The registry gives the series of a meter in no fixed order.
        assertThat(listBreaches(Map.of("outbox.age", ExpectedMeter.measuredIn("seconds", "outcome"))))
                .containsExactlyInAnyOrder(
                        "outbox.age: has the base unit minutes, expected seconds",
                        "outbox.age: has the base unit none, expected seconds");
    }

    @Test
    void reportsEveryBreachOfEveryMeterInTheOrderOfTheNames() {
        registry.counter("saga.window.seconds");
        registry.counter("money.moved", "user", "1");

        assertThat(listBreaches(Map.of("money.moved", ExpectedMeter.withoutUnit())))
                .containsExactly(
                        "money.moved: has the tag user, which its table entry does not allow",
                        "saga.window.seconds: starts with neither a business term nor a listed mechanism",
                        "saga.window.seconds: writes the unit seconds in its name",
                        "saga.window.seconds: is not in the table of expected meters");
    }

    private static List<String> listDeclarerBreaches(
            Map<String, ExpectedMeter> expected, List<String> declaringClasses) {
        return MeterRules.listBreaches(
                FIXTURES, FIXTURE_PACKAGE, VOCABULARY, expected, declaringClasses, type -> mock(type));
    }

    @Test
    void registersTheDeclaringClassesWithTheirOtherDependenciesStubbed() {
        JavaClasses adapters = new ClassFileImporter().importPackages(FIXTURE_PACKAGE + ".adapter");

        assertThat(MeterRules.listBreaches(
                        adapters,
                        FIXTURE_PACKAGE,
                        VOCABULARY,
                        Map.of(
                                "account.registered",
                                ExpectedMeter.withoutUnit(),
                                "outbox.quarantined.keys",
                                ExpectedMeter.withoutUnit()),
                        List.of(
                                "adapter.out.metrics.micrometer.AccountMetricsMicrometerAdapter",
                                "adapter.out.outbox.AccountOutboxMetrics"),
                        type -> mock(type)))
                .isEmpty();
    }

    @Test
    void refusesADeclaringClassThatDeclaresNoMeterWhenBuilt() {
        assertThat(listDeclarerBreaches(
                        Map.of("account.registered", ExpectedMeter.withoutUnit()),
                        List.of(
                                "adapter.out.metrics.micrometer.AccountMetricsMicrometerAdapter",
                                "adapter.out.outbox.AccountOutboxMetrics",
                                "config.AccountMetricsConfig",
                                "domain.AccountTally")))
                .containsExactly(
                        "config.AccountMetricsConfig: declares no meter when built",
                        "domain.AccountTally: declares no meter when built",
                        "outbox.quarantined.keys: is not in the table of expected meters");
    }

    @Test
    void judgesTheProductionClassesOfThePackageAndNotItsTestClasses() {
        String buildRules = "dev.treyer.sagapay.buildrules";

        assertThat(MeterRules.listBreaches(buildRules, VOCABULARY, Map.of(), List.of(), type -> mock(type)))
                .containsExactly("metrics.MeterRules: uses a meter registry or binder and is not registered");
    }

    @Test
    void refusesAClassUsingARegistryOrABinderThatIsNotRegistered() {
        assertThat(listDeclarerBreaches(Map.of(), List.of()))
                .containsExactly(
                        "adapter.out.metrics.micrometer.AccountMetricsMicrometerAdapter"
                                + ": uses a meter registry or binder and is not registered",
                        "adapter.out.outbox.AccountOutboxMetrics"
                                + ": uses a meter registry or binder and is not registered",
                        "config.AccountMetricsConfig: uses a meter registry or binder and is not registered",
                        "domain.AccountTally: uses a meter registry or binder and is not registered");
    }

    @ParameterizedTest
    @ValueSource(strings = {"adapter.out.outbox.AccountOutboxTable", "config.AccountReportConfig"})
    void failsOnADeclaringClassWithoutASingleConstructor(String declaringClass) {
        assertThatThrownBy(() -> listDeclarerBreaches(Map.of(), List.of(declaringClass)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(FIXTURE_PACKAGE + "." + declaringClass
                        + " cannot be registered: it does not have exactly one constructor");
    }

    @Test
    void failsOnADeclaringClassThatDoesNotExist() {
        assertThatThrownBy(() -> listDeclarerBreaches(Map.of(), List.of("adapter.out.Missing")))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(FIXTURE_PACKAGE + ".adapter.out.Missing cannot be registered");
    }
}
