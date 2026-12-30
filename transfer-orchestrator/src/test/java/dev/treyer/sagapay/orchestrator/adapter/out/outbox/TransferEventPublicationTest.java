package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import dev.treyer.sagapay.orchestrator.EventPayloads;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Every event of {@code payments.transfers}, from the outbox port to the topic. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "outbox.poll-interval-ms=3600000")
class TransferEventPublicationTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.123456Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00.654321Z");

    @Autowired
    private OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;

    @Autowired
    private TransferEventOutboxRelayJob relayJob;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private KafkaContainer kafkaContainer;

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
                                dev.treyer.sagapay.transfer.v1.FailureReason.POST_REJECTED)));
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("Each event reaches the topic as the bytes of its row, under headers built from the row")
    void eachEventIsPublishedAsItsRowHoldsIt(
            String type, Function<Transfer, OutgoingTransferEvent> build, Function<Transfer, SpecificRecord> expected) {
        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                "rent",
                AT);

        outgoingTransferEventPublishing.enqueue(build.apply(transfer));
        Map<String, Object> row = jdbc.queryForMap(
                "select id, event_type, payload, created_at from outbox where aggregate_id = ?", transfer.getId());
        // The run scheduled at startup may hold the publisher lock: a drain then publishes nothing.
        await().untilAsserted(() -> {
            relayJob.drain();
            assertThat(jdbc.queryForObject(
                            "select published_at is not null from outbox where id = ?", Boolean.class, row.get("id")))
                    .isTrue();
        });

        ConsumerRecord<String, byte[]> record =
                publishedRecordKeyedBy(transfer.getSenderId().toString());
        assertThat(row.get("event_type")).isEqualTo(type);
        assertThat(record.value()).isEqualTo((byte[]) row.get("payload"));
        assertThat(headersOf(record))
                .containsExactly(
                        "ce_specversion=1.0",
                        "ce_id=" + row.get("id"),
                        "ce_source=transfer-orchestrator",
                        "ce_type=" + type,
                        "ce_subject=" + transfer.getId(),
                        "ce_time=" + ((Timestamp) row.get("created_at")).toInstant());
        assertThat(EventPayloads.decode(record.value())).isEqualTo(expected.apply(transfer));
    }

    /** The trace header depends on the tracer, not on the row's attributes. */
    private static List<String> headersOf(ConsumerRecord<String, byte[]> record) {
        return StreamSupport.stream(record.headers().spliterator(), false)
                .filter(header -> header.key().startsWith("ce_"))
                .map((Header header) -> header.key() + "=" + new String(header.value(), StandardCharsets.UTF_8))
                .toList();
    }

    private ConsumerRecord<String, byte[]> publishedRecordKeyedBy(String key) {
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(
                Map.of("bootstrap.servers", kafkaContainer.getBootstrapServers()),
                new StringDeserializer(),
                new ByteArrayDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor("payments.transfers").stream()
                    .map(partition -> new TopicPartition(partition.topic(), partition.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (found.isEmpty() && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(record -> {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                });
            }
            assertThat(found).hasSize(1);
            return found.getFirst();
        }
    }
}
