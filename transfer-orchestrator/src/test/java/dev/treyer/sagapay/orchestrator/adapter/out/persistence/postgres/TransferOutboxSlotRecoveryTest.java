package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.OutboxDeployment;
import dev.treyer.sagapay.orchestrator.PublishingTestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.TransfersTopic;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

/**
 * The operator's procedure for a lost replication slot, with the settings the repository gives it:
 * every row the outbox still holds is published again, those stored while no slot kept them
 * included.
 */
// The database of this context loses its slot: no other test may share it.
@DirtiesContext
@Import(PublishingTestcontainersConfiguration.class)
@SpringBootTest
// The rows of this test are stored at a past instant: the purge would delete them before the
// republication.
@TestPropertySource(properties = "outbox.purge.interval-ms=3600000")
class TransferOutboxSlotRecoveryTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Duration PATIENCE = Duration.ofSeconds(150);
    private static final Path DEBEZIUM = Path.of("../infra/debezium");

    @Autowired
    private OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;

    @Autowired
    private OutboxDeployment deployment;

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private PostgreSQLContainer postgres;

    private Transfer store(UUID senderId, Instant at) {
        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                senderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                "rent",
                at);
        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(transfer, at));
        return transfer;
    }

    private String sql(String statement) throws IOException, InterruptedException {
        Container.ExecResult result = postgres.execInContainer(
                "psql",
                "-U",
                postgres.getUsername(),
                "-d",
                postgres.getDatabaseName(),
                "-v",
                "ON_ERROR_STOP=1",
                "-Atc",
                statement);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout().strip();
    }

    private static String connectorConfiguration() throws IOException {
        return Files.readString(DEBEZIUM.resolve("orchestrator-outbox-connector.json"));
    }

    /**
     * The connector's configuration with the settings of a republication over it, as the procedure
     * merges them.
     */
    private static String republicationConfiguration() throws IOException {
        ObjectNode configuration = (ObjectNode) JsonMapper.shared().readTree(connectorConfiguration());
        configuration.setAll((ObjectNode)
                JsonMapper.shared().readTree(Files.readString(DEBEZIUM.resolve("outbox-republication.json"))));
        return configuration.toString();
    }

    /**
     * Moves the log past what the database keeps for a slot, 1 GB with the settings of the local
     * stack, then lets a checkpoint drop it, as happens when a connector stays stopped. Switching
     * segments writes next to nothing.
     */
    private void loseSlot() throws IOException, InterruptedException {
        sql("do $$ begin for i in 1..70 loop perform pg_logical_emit_message(true, 'filler', 'x'); commit; "
                + "perform pg_switch_wal(); end loop; end $$");
        sql("checkpoint");
    }

    private UUID storedEventId(Transfer transfer) throws IOException, InterruptedException {
        return UUID.fromString(sql("select id from outbox where aggregate_id = '%s'".formatted(transfer.getId())));
    }

    /** Each publication expected, by its transfer and by the identity of the event stored for it. */
    private void awaitPublications(UUID senderId, List<Transfer> expected) throws IOException, InterruptedException {
        List<Tuple> publications = new ArrayList<>();
        for (Transfer transfer : expected) {
            publications.add(
                    tuple(transfer.getId().toString(), storedEventId(transfer).toString()));
        }
        await().atMost(PATIENCE).untilAsserted(() -> {
            List<ConsumerRecord<String, byte[]>> records =
                    TransfersTopic.recordsKeyedBy(kafkaContainer.getBootstrapServers(), senderId.toString());
            assertThat(new ArrayList<>(records))
                    .extracting(
                            record -> TransfersTopic.headerOf(record, "ce_subject"),
                            record -> TransfersTopic.headerOf(record, "ce_id"))
                    .containsExactlyElementsOf(publications);
        });
    }

    @Test
    @Tag("M3-S20")
    @DisplayName(
            "A transfer event republished after a crash keeps its identity: a lost slot, recreated, gets every row again")
    void theRowsOfTheOutboxArePublishedAgainAfterALostSlot() throws Exception {
        UUID senderId = UUID.randomUUID();
        Transfer first = store(senderId, AT);
        Transfer second = store(senderId, AT.plusSeconds(1));
        awaitPublications(senderId, List.of(first, second));
        // Moves the first row behind the second in the table: only an ordered read keeps the order stored.
        sql("update outbox set aggregate_type = aggregate_type where aggregate_id = '%s'".formatted(first.getId()));

        deployment.stopConnector();
        loseSlot();
        assertThat(sql("select wal_status, invalidation_reason from pg_replication_slots"))
                .isEqualTo("lost|wal_removed");
        Transfer storedWithoutSlot = store(senderId, AT.plusSeconds(2));

        deployment.callConnector("DELETE", "/offsets", "");
        sql("select pg_drop_replication_slot('orchestrator_outbox')");
        Container.ExecResult recreation = deployment.runScript(OutboxDeployment.CONNECTOR_PASSWORD);
        assertThat(recreation.getExitCode()).as(recreation.getStderr()).isZero();
        // A snapshot reads the table, which the role of the connector may not do: the procedure
        // lets it for this run.
        sql("grant select on outbox to orchestrator_connector");
        deployment.callConnector("PUT", "/config", republicationConfiguration());
        deployment.resumeConnector();

        awaitPublications(senderId, List.of(first, second, first, second, storedWithoutSlot));
        // The mark of the snapshot leaves the offset once the connector reads the log again: from
        // then on its own configuration takes no snapshot away from it.
        await().atMost(PATIENCE).until(() -> {
            JsonNode offsets = deployment.readConnector("/offsets").path("offsets");
            return !offsets.isEmpty() && !offsets.get(0).path("offset").has("snapshot");
        });
        sql("revoke select on outbox from orchestrator_connector");
        deployment.callConnector("PUT", "/config", connectorConfiguration());
        deployment.awaitRunning();
        Transfer storedAfterwards = store(senderId, AT.plusSeconds(3));

        awaitPublications(senderId, List.of(first, second, first, second, storedWithoutSlot, storedAfterwards));
    }
}
