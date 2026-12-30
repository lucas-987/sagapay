package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.fraud.SchemaRegistryContainer;
import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import dev.treyer.sagapay.fraud.TransferEventTestPayloads;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The service reads a registry of its own, which the test then stops. */
@Import({TestcontainersConfiguration.class, SchemaRegistryOutageTest.OwnRegistry.class})
@SpringBootTest
class SchemaRegistryOutageTest {

    private static final GenericContainer<?> REGISTRY = SchemaRegistryContainer.start();

    @TestConfiguration
    static class OwnRegistry {
        @Bean
        @Primary
        AvroSchemaRegistryClient ownAvroSchemaRegistryClient() {
            return new AvroSchemaRegistryClient(SchemaRegistryContainer.urlOf(REGISTRY), Duration.ofSeconds(5));
        }
    }

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterAll
    static void stopRegistry() {
        REGISTRY.stop();
    }

    @Test
    @DisplayName("A running service goes on screening without the registry, and one starting then does not start")
    void theRegistryIsNeededToStartAndNotToGoOn() {
        String url = SchemaRegistryContainer.urlOf(REGISTRY).toString();
        // Encoded against the tests' shared registry: both were filled in the same order, so the
        // identifiers are the same.
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        byte[] reservation =
                TransferEventTestPayloads.encode("FundsReserved", transfer, sender, UUID.randomUUID(), "20.00");
        REGISTRY.stop();

        DefaultKafkaProducerFactory<String, byte[]> producerFactory =
                TransferEventTestPayloads.producerFactory(kafkaContainer);
        try {
            new KafkaTemplate<>(producerFactory)
                    .send(TransferEventTestPayloads.record(
                            sender.toString(), UUID.randomUUID().toString(), "FundsReserved.v1", reservation))
                    .join();
        } finally {
            producerFactory.destroy();
        }

        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "select count(*) from outbox where aggregate_id = ?", Integer.class, transfer))
                        .isEqualTo(1));
        new ApplicationContextRunner()
                .withUserConfiguration(AvroEventConfig.class)
                .withPropertyValues("schema-registry.url=" + url, "schema-registry.timeout-ms=5000")
                .run(context ->
                        assertThat(context).getFailure().hasStackTraceContaining("SchemaRegistryUnavailableException"));
    }
}
