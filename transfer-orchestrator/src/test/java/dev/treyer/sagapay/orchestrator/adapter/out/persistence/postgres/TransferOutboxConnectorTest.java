package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.EventPayloads;
import dev.treyer.sagapay.orchestrator.OutboxDeployment;
import dev.treyer.sagapay.orchestrator.PublishingTestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.TransfersTopic;
import dev.treyer.sagapay.orchestrator.application.port.in.PurgeExpiredTransferEventsUseCase;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** The publication of the orchestrator's outbox, from the outbox port to {@code payments.transfers}. */
@AutoConfigureTracing
@Import({PublishingTestcontainersConfiguration.class, TransferOutboxConnectorTest.RealPartitions.class})
@SpringBootTest
// Only the explicit call may run the purge: the rows of these tests are stored at a past instant.
@TestPropertySource(properties = "outbox.purge.interval-ms=3600000")
class TransferOutboxConnectorTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.123456Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00.654321Z");
    private static final Duration PATIENCE = Duration.ofSeconds(90);
    private static final String HEARTBEAT_TOPIC = "__debezium-heartbeat.orchestrator";

    @Autowired
    private OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;

    @Autowired
    private OutboxDeployment deployment;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private Tracer tracer;

    @Autowired
    private PurgeExpiredTransferEventsUseCase purgeExpiredTransferEventsUseCase;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private PostgreSQLContainer postgres;

    // The partition count of the real topic: records of one sender must share a partition among several.
    @TestConfiguration(proxyBeanMethods = false)
    static class RealPartitions {
        @Bean
        NewTopic transfersTopic() {
            return TopicBuilder.name(TransfersTopic.NAME)
                    .partitions(6)
                    .replicas(1)
                    .build();
        }
    }

    private static Transfer transferFrom(UUID senderId) {
        return new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                senderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                "rent",
                AT);
    }

    private static Arguments event(
            String type, Function<Transfer, OutgoingTransferEvent> build, Function<Transfer, SpecificRecord> expected) {
        return Arguments.argumentSet(type, type, build, expected);
    }

    static Stream<Arguments> events() {
        return Stream.of(
                event(
                        "TransferInitiated.v1",
                        t -> new OutgoingTransferEvent.TransferInitiated(t, AT),
                        t -> new TransferInitiated(t.getId(), t.getSenderId(), t.getRecipientId(), "25.0000", "EUR")),
                event(
                        "FundsReserved.v1",
                        t -> new OutgoingTransferEvent.FundsReserved(t, AT),
                        t -> new FundsReserved(t.getId(), t.getSenderId(), t.getRecipientId(), "25.0000", "EUR")),
                event(
                        "TransferPosted.v1",
                        t -> new OutgoingTransferEvent.TransferPosted(t, AT),
                        t -> new TransferPosted(t.getId(), t.getSenderId(), t.getRecipientId(), "25.0000", "EUR")),
                event(
                        "TransferBlocked.v1",
                        t -> new OutgoingTransferEvent.TransferBlocked(t, AT, DEADLINE),
                        t -> new TransferBlocked(
                                t.getId(), t.getSenderId(), t.getRecipientId(), "25.0000", "EUR", DEADLINE)),
                event(
                        "TransferFailed.v1",
                        t -> new OutgoingTransferEvent.TransferFailed(t, AT, TransferFailureReason.POST_REJECTED),
                        t -> new TransferFailed(
                                t.getId(),
                                t.getSenderId(),
                                t.getRecipientId(),
                                "25.0000",
                                "EUR",
                                FailureReason.POST_REJECTED)));
    }

    private List<ConsumerRecord<String, byte[]>> awaitRecords(UUID senderId, int count) {
        List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
        await().atMost(PATIENCE).untilAsserted(() -> {
            records.clear();
            records.addAll(TransfersTopic.recordsKeyedBy(kafkaContainer.getBootstrapServers(), senderId.toString()));
            assertThat(records).hasSize(count);
        });
        return records;
    }

    private Map<String, Object> rowOf(Transfer transfer) {
        return jdbc.queryForMap(
                "select id, event_type, payload, created_at from outbox where aggregate_id = ?", transfer.getId());
    }

    private static Map<String, String> headersOf(ConsumerRecord<String, byte[]> record) {
        Map<String, String> headers = new HashMap<>();
        for (Header header : record.headers()) {
            String value = header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8);
            assertThat(headers.containsKey(header.key()))
                    .as("one %s header", header.key())
                    .isFalse();
            headers.put(header.key(), value);
        }
        return headers;
    }

    /**
     * The headers of the publication of the row of {@code transfer}; {@code ce_time} is compared as
     * an instant.
     */
    private void assertPublishedAsStored(
            ConsumerRecord<String, byte[]> record, Transfer transfer, String type, String traceparent) {
        Map<String, Object> row = rowOf(transfer);
        Map<String, String> headers = headersOf(record);

        assertThat(row.get("event_type")).isEqualTo(type);
        assertThat(record.value()).isEqualTo((byte[]) row.get("payload"));
        assertThat(Instant.parse(headers.remove("ce_time"))).isEqualTo(((Timestamp) row.get("created_at")).toInstant());
        Map<String, String> expected = new HashMap<>();
        expected.put("ce_specversion", "1.0");
        expected.put("ce_id", row.get("id").toString());
        expected.put("ce_source", "transfer-orchestrator");
        expected.put("ce_type", type);
        expected.put("ce_subject", transfer.getId().toString());
        expected.put("traceparent", traceparent);
        assertThat(headers).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("Each event is published as the bytes of its row, keyed by the sender, its attributes in headers")
    void eachEventIsPublishedAsItsRowHoldsIt(
            String type, Function<Transfer, OutgoingTransferEvent> build, Function<Transfer, SpecificRecord> expected) {
        Transfer transfer = transferFrom(UUID.randomUUID());
        Span span = tracer.nextSpan().name("test").start();

        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            outgoingTransferEventPublishing.enqueue(build.apply(transfer));
        } finally {
            span.end();
        }

        ConsumerRecord<String, byte[]> record =
                awaitRecords(transfer.getSenderId(), 1).getFirst();
        assertPublishedAsStored(
                record,
                transfer,
                type,
                "00-%s-%s-01".formatted(span.context().traceId(), span.context().spanId()));
        assertThat(EventPayloads.decode(record.value())).isEqualTo(expected.apply(transfer));
    }

    @Test
    void aRowStoredOutsideAnyTraceIsPublishedWithATraceparentWithoutValue() {
        Transfer transfer = transferFrom(UUID.randomUUID());

        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(transfer, AT));

        assertPublishedAsStored(
                awaitRecords(transfer.getSenderId(), 1).getFirst(), transfer, "TransferInitiated.v1", null);
    }

    @Test
    void theEventsOfASenderArriveInTheOrderInWhichTheyWereStored() {
        UUID senderId = UUID.randomUUID();
        List<Transfer> transfers =
                IntStream.range(0, 20).mapToObj(index -> transferFrom(senderId)).toList();

        transfers.forEach(transfer ->
                outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(transfer, AT)));

        assertThat(awaitRecords(senderId, transfers.size()))
                .extracting(record -> headersOf(record).get("ce_subject"))
                .containsExactlyElementsOf(transfers.stream()
                        .map(transfer -> transfer.getId().toString())
                        .toList());
    }

    @Test
    void anEventOfARolledBackTransactionIsNotPublished() {
        UUID senderId = UUID.randomUUID();
        Transfer committed = transferFrom(senderId);

        transaction.executeWithoutResult(status -> {
            outgoingTransferEventPublishing.enqueue(
                    new OutgoingTransferEvent.TransferInitiated(transferFrom(senderId), AT));
            status.setRollbackOnly();
        });
        // Stored after the rolled back one in the log: once it arrives, the other would have too.
        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(committed, AT));

        assertThat(awaitRecords(senderId, 1))
                .extracting(record -> headersOf(record).get("ce_subject"))
                .containsExactly(committed.getId().toString());
    }

    @Test
    void theDeletionOfAPublishedRowPublishesNothing() {
        UUID senderId = UUID.randomUUID();
        Transfer deleted = transferFrom(senderId);
        Transfer following = transferFrom(senderId);
        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(deleted, AT));
        awaitRecords(senderId, 1);
        jdbc.update("update outbox set created_at = now() - interval '4 days' where aggregate_id = ?", deleted.getId());

        purgeExpiredTransferEventsUseCase.purgeExpiredTransferEvents();

        assertThat(jdbc.queryForList("select id from outbox where aggregate_id = ?", UUID.class, deleted.getId()))
                .isEmpty();
        // Stored after the deletion in the log: once it arrives, a record of the deletion would have too.
        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(following, AT));
        assertThat(awaitRecords(senderId, 2))
                .extracting(record -> headersOf(record).get("ce_subject"))
                .containsExactly(deleted.getId().toString(), following.getId().toString());
    }

    @Test
    @DisplayName("The connector sends heartbeats, which its converters can write")
    void theConnectorSendsHeartbeatsWhileNothingIsStored() {
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(
                Map.of("bootstrap.servers", kafkaContainer.getBootstrapServers()),
                new StringDeserializer(),
                new ByteArrayDeserializer())) {
            TopicPartition heartbeats = new TopicPartition(HEARTBEAT_TOPIC, 0);
            consumer.assign(List.of(heartbeats));
            consumer.seekToEnd(List.of(heartbeats));
            long start = consumer.position(heartbeats);

            await().atMost(PATIENCE).untilAsserted(() -> {
                consumer.poll(Duration.ofMillis(200));
                assertThat(consumer.position(heartbeats)).isGreaterThan(start);
            });
        }
        deployment.awaitRunning();
    }

    @Test
    void aSecondDeploymentSucceedsAndLeavesTheConnectorRunning() throws Exception {
        Container.ExecResult result = deployment.runScript(OutboxDeployment.CONNECTOR_PASSWORD);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();

        deployment.registerConnector();

        assertThat(jdbc.queryForList("select slot_name from pg_replication_slots", String.class))
                .containsExactly("orchestrator_outbox");
    }

    @Test
    void eventsStoredWhileTheConnectorIsStoppedArePublishedInOrderWhenItResumes() throws Exception {
        UUID senderId = UUID.randomUUID();
        Transfer first = transferFrom(senderId);
        Transfer second = transferFrom(senderId);
        deployment.stopConnector();

        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(first, AT));
        outgoingTransferEventPublishing.enqueue(new OutgoingTransferEvent.TransferInitiated(second, AT));
        deployment.resumeConnector();

        assertThat(awaitRecords(senderId, 2))
                .extracting(record -> headersOf(record).get("ce_subject"))
                .containsExactly(first.getId().toString(), second.getId().toString());
        deployment.awaitRunning();
    }

    @Test
    void aSecondDeploymentGivesTheRoleOfTheConnectorItsNewPassword() throws Exception {
        String rotated = "rotated-secret";
        try {
            Container.ExecResult result = deployment.runScript(rotated);
            assertThat(result.getExitCode()).as(result.getStderr()).isZero();

            assertThat(queryAsConnector(rotated)).isEqualTo(1);
            assertThatThrownBy(() -> queryAsConnector(OutboxDeployment.CONNECTOR_PASSWORD))
                    .rootCause()
                    .hasMessage("FATAL: password authentication failed for user \"orchestrator_connector\"");
        } finally {
            deployment.runScript(OutboxDeployment.CONNECTOR_PASSWORD);
        }
    }

    @Test
    void theDeploymentRefusesAnEmptyConnectorPassword() throws Exception {
        Container.ExecResult result = deployment.runScript("");

        assertThat(result.getExitCode()).isEqualTo(1);
        assertThat(result.getStderr()).isEqualTo("set ORCHESTRATOR_CONNECTOR_PASSWORD in .env\n");
        assertThat(result.getStdout()).isEmpty();
    }

    @ParameterizedTest(name = "the deployment refuses [{0}] and says how to call it")
    @ValueSource(strings = {"", "ledger"})
    void theDeploymentRefusesAnArgumentThatNamesNoService(String argument) throws Exception {
        Container.ExecResult result = postgres.execInContainer("sh", "-c", "sh /debezium/create-outbox.sh " + argument);

        assertThat(result.getExitCode()).isEqualTo(2);
        assertThat(result.getStderr()).isEqualTo("usage: create-outbox.sh orchestrator|fraud\n");
        assertThat(result.getStdout()).isEmpty();
    }

    private JdbcTemplate connectorRole(String password) {
        return new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), "orchestrator_connector", password));
    }

    private Integer queryAsConnector(String password) {
        return connectorRole(password).queryForObject("select 1", Integer.class);
    }

    @ParameterizedTest(name = "{0} is refused to the role of the connector")
    @CsvSource(delimiter = '|', textBlock = """
                    select * from transfers                                          | transfers
                    select * from saga_steps                                         | saga_steps
                    select * from processed_events                                   | processed_events
                    select * from outbox                                             | outbox
                    insert into transfers (id) values (gen_random_uuid())            | transfers
                    update transfers set currency = 'EUR'                            | transfers
                    delete from transfers                                            | transfers
                    insert into saga_steps (transfer_id) values (gen_random_uuid())  | saga_steps
                    insert into processed_events (consumer) values ('c')             | processed_events
                    insert into outbox (aggregate_type) values ('a')                 | outbox
                    update outbox set aggregate_type = 'a'                           | outbox
                    delete from outbox                                               | outbox
                    truncate outbox                                                  | outbox
                    """)
    void theRoleOfTheConnectorCanNeitherReadNorWriteATable(String statement, String table) {
        JdbcTemplate connector = connectorRole(OutboxDeployment.CONNECTOR_PASSWORD);

        assertThatThrownBy(() -> connector.execute(statement))
                .rootCause()
                .hasMessage("ERROR: permission denied for table " + table);
    }
}
