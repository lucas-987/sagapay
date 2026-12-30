package dev.treyer.sagapay.orchestrator.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.validation.FieldError;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxPurgePropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OutboxPurgeProperties.class)
    static class Binding {}

    private static final ApplicationContextRunner RUNNER =
            new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @ParameterizedTest(name = "retention [{0}], batch size {1}")
    @CsvSource({
        "0s, 5000, retention",
        "-1d, 5000, retention",
        "'', 5000, retention",
        "3d, 0, batchSize",
        "3d, -1, batchSize"
    })
    void aPurgeThatWouldDeleteRecentRowsOrNothingIsRefused(String retention, String batchSize, String refused) {
        RUNNER.withPropertyValues("outbox.purge.retention=" + retention, "outbox.purge.batch-size=" + batchSize)
                .run(context ->
                        assertThat(refusedFields(context.getStartupFailure())).containsExactly(refused));
    }

    private static List<String> refusedFields(Throwable failure) {
        BindValidationException refusal = Stream.iterate(failure, Objects::nonNull, Throwable::getCause)
                .filter(BindValidationException.class::isInstance)
                .map(BindValidationException.class::cast)
                .findFirst()
                .orElseThrow();
        return refusal.getValidationErrors().getAllErrors().stream()
                .map(error -> ((FieldError) error).getField())
                .toList();
    }

    @Test
    void theSmallestRetentionAndBatchSizeAreAccepted() {
        assertBound("1ns", 1, new OutboxPurgeProperties(Duration.ofNanos(1), 1));
    }

    @Test
    void aRetentionWrittenWithoutAUnitIsInDays() {
        assertBound("3", 5000, new OutboxPurgeProperties(Duration.ofDays(3), 5000));
    }

    private static void assertBound(String retention, int batchSize, OutboxPurgeProperties expected) {
        RUNNER.withPropertyValues("outbox.purge.retention=" + retention, "outbox.purge.batch-size=" + batchSize)
                .run(context ->
                        assertThat(context.getBean(OutboxPurgeProperties.class)).isEqualTo(expected));
    }

    /**
     * What the service binds at startup: the shipped {@code application.properties} plus the
     * environment variables of the process.
     */
    private static OutboxPurgeProperties boundFromTheShippedFileWith(Map<String, Object> environmentVariables)
            throws IOException {
        return Binder.get(shippedEnvironmentWith(environmentVariables))
                .bind("outbox.purge", OutboxPurgeProperties.class)
                .get();
    }

    private static StandardEnvironment shippedEnvironmentWith(Map<String, Object> environmentVariables)
            throws IOException {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment
                .getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environmentVariables));
        environment
                .getPropertySources()
                .addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
        return environment;
    }

    @Test
    void rowsAreKeptThreeDaysAndDeletedByBatchesOfFiveThousandByDefault() throws IOException {
        assertThat(boundFromTheShippedFileWith(Map.of()))
                .isEqualTo(new OutboxPurgeProperties(Duration.ofDays(3), 5000));
    }

    @Test
    void theRetentionPeriodAndTheBatchSizeComeFromTheEnvironment() throws IOException {
        assertThat(boundFromTheShippedFileWith(
                        Map.of("OUTBOX_PURGE_RETENTION", "7d", "OUTBOX_PURGE_BATCH_SIZE", "100")))
                .isEqualTo(new OutboxPurgeProperties(Duration.ofDays(7), 100));
    }

    @Test
    void aRunStartsEveryFiveSecondsByDefault() throws IOException {
        assertThat(shippedEnvironmentWith(Map.of()).getProperty("outbox.purge.interval-ms"))
                .isEqualTo("5000");
    }

    @Test
    void theIntervalComesFromTheEnvironment() throws IOException {
        assertThat(shippedEnvironmentWith(Map.of("OUTBOX_PURGE_INTERVAL_MS", "100"))
                        .getProperty("outbox.purge.interval-ms"))
                .isEqualTo("100");
    }
}
