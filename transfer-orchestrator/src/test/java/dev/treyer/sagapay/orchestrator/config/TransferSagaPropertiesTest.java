package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.orchestrator.application.service.TransferSagaSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class TransferSagaPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withSystemProperties("SAGAPAY_FRAUD_VERIFICATION_CODE=code")
            .withUserConfiguration(Binding.class);

    @EnableConfigurationProperties({
        TransferSagaProperties.class,
        OutboxProperties.class,
        LedgerProperties.class,
        KafkaRetryProperties.class,
        SchemaRegistryProperties.class
    })
    static class Binding {}

    @Test
    void theDefaultsAreLoadedFromApplicationProperties() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(TransferSagaProperties.class).computeSettings(500))
                    .isEqualTo(new TransferSagaSettings(5000, 10000, 120000, 5000, 100, 100, 8, 30000, 500));
            assertThat(context.getBean(OutboxProperties.class)).isEqualTo(new OutboxProperties(65536));
            assertThat(context.getBean(SchemaRegistryProperties.class))
                    .isEqualTo(
                            new SchemaRegistryProperties(URI.create("http://localhost:8084/apis/registry/v3"), 5000));
            assertThat(context.getBean(KafkaRetryProperties.class)).isEqualTo(new KafkaRetryProperties(3, 1000));
            assertThat(context.getBean(LedgerProperties.class).grpc().deadlineMs())
                    .isEqualTo(500);
        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "saga.resumption.grace-period-ms=-1",
                "saga.resumption.interval-ms=0",
                "saga.resumption.batch-size=0",
                "saga.resumption.max-parallel-ledger-calls=0",
                "saga.resumption.claim-duration-ms=0",
                "saga.expiry.interval-ms=0",
                "saga.expiry.batch-size=0",
                "saga.screening.timeout-ms=0",
                "saga.confirmation.window-ms=0",
                "saga.confirmation.reservation-margin-ms=-1",
                "outbox.max-payload-bytes=0",
                "schema-registry.timeout-ms=0",
                "ledger.grpc.deadline-ms=0",
                "kafka.retry.attempts=-1",
                "kafka.retry.interval-ms=-1"
            })
    void aValueOutOfBoundsStopsTheStart(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }

    @Test
    void aZeroGracePeriodIsAllowed() {
        runner.withPropertyValues("saga.resumption.grace-period-ms=0")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
