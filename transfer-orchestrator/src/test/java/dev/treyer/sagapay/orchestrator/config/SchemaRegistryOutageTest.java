package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.orchestrator.SchemaRegistryContainer;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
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
import org.testcontainers.containers.GenericContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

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
    private OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterAll
    static void stopRegistry() {
        REGISTRY.stop();
    }

    @Test
    @DisplayName("A running service goes on writing events without the registry, and one starting then does not start")
    void theRegistryIsNeededToStartAndNotToGoOn() {
        String url = SchemaRegistryContainer.urlOf(REGISTRY).toString();
        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                null,
                Instant.now());
        REGISTRY.stop();

        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferPosted(transfer, Instant.now()));

        assertThat(jdbc.queryForObject(
                        "select count(*) from outbox where aggregate_id = ?", Integer.class, transfer.getId()))
                .isEqualTo(1);
        new ApplicationContextRunner()
                .withUserConfiguration(AvroEventConfig.class)
                .withPropertyValues("schema-registry.url=" + url, "schema-registry.timeout-ms=5000")
                .run(context ->
                        assertThat(context).getFailure().hasStackTraceContaining("SchemaRegistryUnavailableException"));
    }
}
