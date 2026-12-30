package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.FraudResultTestPayloads;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The topics have one partition, so records are consumed in the order they are sent. */
@Import({TestcontainersConfiguration.class, FraudResultsConsumerTest.TestBeans.class})
// Only the listener may move the transfers.
@TestPropertySource(properties = "saga.resumption.interval-ms=3600000")
@SpringBootTest
class FraudResultsConsumerTest {

    private static final String RESULTS_TOPIC = "payments.fraud.results";
    private static final String DEAD_LETTER_TOPIC = "payments.fraud.results.DLT";
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Autowired
    private KafkaTemplate<String, byte[]> kafka;

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RecordingLedger ledger;

    @Autowired
    private DefaultErrorHandler fraudResultsErrorHandler;

    private final Map<String, Integer> deliveries = new ConcurrentHashMap<>();

    @BeforeEach
    void forgetEarlierPosts() {
        ledger.postedTransferIds.clear();
        ledger.releasedReservationIds.clear();
        deliveries.clear();
        fraudResultsErrorHandler.setRetryListeners(
                (record, exception, attempt) -> deliveries.merge((String) record.key(), 1, Integer::sum));
    }

    private UUID insertTransfer(String status) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, reservation_id,
                    reservation_expires_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now() + interval '1 hour')
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                status,
                UUID.randomUUID());
        return id;
    }

    private void send(ProducerRecord<String, byte[]> record) {
        kafka.send(record).join();
    }

    private void awaitStatus(UUID transferId, String status) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(statusOf(transferId)).isEqualTo(status));
    }

    private String statusOf(UUID transferId) {
        return jdbcTemplate.queryForObject("select status::text from transfers where id = ?", String.class, transferId);
    }

    private int processedEventCount(UUID eventId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from processed_events where event_id = ?", Integer.class, eventId);
    }

    /** The dead-lettered records of one transfer: the topic is shared by the tests of the class. */
    private List<ConsumerRecord<String, byte[]>> deadLettersOf(UUID transferId) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                kafkaContainer.getBootstrapServers(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                "earliest");
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer =
                new KafkaConsumer<>(config, new StringDeserializer(), new ByteArrayDeserializer())) {
            TopicPartition partition = new TopicPartition(DEAD_LETTER_TOPIC, 0);
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            long end = consumer.endOffsets(List.of(partition)).get(partition);
            while (consumer.position(partition) < end) {
                for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofSeconds(1))) {
                    if (transferId.toString().equals(record.key())) {
                        found.add(record);
                    }
                }
            }
        }
        return found;
    }

    private static String headerOf(Headers headers, String name) {
        Header header = headers.lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private void assertDeadLetteredAsSent(UUID transferId, ProducerRecord<String, byte[]> sent) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(deadLettersOf(transferId)).hasSize(1));
        ConsumerRecord<String, byte[]> deadLetter = deadLettersOf(transferId).getFirst();
        assertThat(deadLetter.value()).isEqualTo(sent.value());
        assertThat(headerOf(deadLetter.headers(), "ce_type")).isEqualTo(headerOf(sent.headers(), "ce_type"));
        assertThat(headerOf(deadLetter.headers(), "ce_id")).isEqualTo(headerOf(sent.headers(), "ce_id"));
    }

    @Test
    void aClearedResultSettlesTheTransfer() {
        UUID transfer = insertTransfer("SCREENING");
        UUID eventId = UUID.randomUUID();

        send(FraudResultTestPayloads.cleared(eventId, transfer));
        awaitStatus(transfer, "POSTED");

        assertThat(processedEventCount(eventId)).isEqualTo(1);
    }

    @Test
    void aFlaggedResultHoldsTheTransferWithItsScore() {
        UUID transfer = insertTransfer("SCREENING");

        send(FraudResultTestPayloads.flagged(UUID.randomUUID(), transfer));
        awaitStatus(transfer, "BLOCKED");

        assertThat(jdbcTemplate.queryForObject(
                        "select fraud_score from transfers where id = ?", BigDecimal.class, transfer))
                .isEqualByComparingTo("0.92");
        assertThat(ledger.postedTransferIds).isEmpty();
    }

    @Test
    @Tag("M3-S03")
    @DisplayName("A screening result delivered twice is applied once")
    void aResultDeliveredTwiceIsAppliedOnce() {
        UUID screened = insertTransfer("SCREENING");
        UUID marker = insertTransfer("SCREENING");
        UUID eventId = UUID.randomUUID();
        ProducerRecord<String, byte[]> result = FraudResultTestPayloads.cleared(eventId, screened);

        send(result);
        send(result);
        send(FraudResultTestPayloads.cleared(UUID.randomUUID(), marker));
        awaitStatus(marker, "POSTED");

        assertThat(ledger.postedTransferIds).containsExactly(screened.toString(), marker.toString());
        assertThat(processedEventCount(eventId)).isEqualTo(1);
        assertThat(deadLettersOf(screened)).isEmpty();
    }

    @Test
    @Tag("M3-S04")
    @DisplayName("A result for a transfer no longer being screened is recorded and ignored")
    void aResultForATransferThatLeftScreeningIsRecordedAndIgnored() {
        UUID left = insertTransfer("FAILED");
        UUID marker = insertTransfer("SCREENING");
        UUID eventId = UUID.randomUUID();

        send(FraudResultTestPayloads.cleared(eventId, left));
        send(FraudResultTestPayloads.cleared(UUID.randomUUID(), marker));
        awaitStatus(marker, "POSTED");

        assertThat(processedEventCount(eventId)).isEqualTo(1);
        assertThat(ledger.postedTransferIds).containsExactly(marker.toString());
        assertThat(ledger.releasedReservationIds).isEmpty();
        assertThat(statusOf(left)).isEqualTo("FAILED");
    }

    @Test
    @Tag("M3-S06")
    @DisplayName("An unreadable screening result is set aside without blocking the next ones")
    void anUnreadableResultIsDeadLetteredAndTheTransferFailsAtItsScreeningDeadline() {
        UUID screened = insertTransfer("SCREENING");
        jdbcTemplate.update(
                "insert into saga_steps (transfer_id, step, outcome, deadline)"
                        + " values (?, 'SCREEN', 'RETRY', now() + interval '3 seconds')",
                screened);
        UUID next = insertTransfer("SCREENING");
        ProducerRecord<String, byte[]> unreadable = FraudResultTestPayloads.record(
                UUID.randomUUID().toString(),
                "TransferCleared.v1",
                screened,
                "not avro".getBytes(StandardCharsets.UTF_8));

        send(unreadable);
        send(FraudResultTestPayloads.cleared(UUID.randomUUID(), next));
        awaitStatus(next, "POSTED");

        assertDeadLetteredAsSent(screened, unreadable);
        awaitStatus(screened, "FAILED");
        assertThat(jdbcTemplate.queryForObject(
                        "select failure_reason from transfers where id = ?", String.class, screened))
                .isEqualTo("SCREENING_TIMEOUT");
    }

    static Stream<Arguments> unusableResults() {
        Function<UUID, byte[]> result = FraudResultTestPayloads::encodedCleared;
        Function<UUID, byte[]> none = transfer -> null;
        return Stream.of(
                Arguments.of("unknown type", "TransferHeld.v1", true, result),
                Arguments.of("unknown version", "TransferCleared.v2", true, result),
                Arguments.of("no ce_type header", null, true, result),
                Arguments.of("no ce_id header", "TransferCleared.v1", false, result),
                Arguments.of("another event than its type", "TransferFlagged.v1", true, result),
                Arguments.of("no value", "TransferCleared.v1", true, none));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableResults")
    void anUnusableResultIsDeadLetteredAsItArrivedAndLeavesTheTransferScreening(
            String name, String type, boolean hasId, Function<UUID, byte[]> value) {
        UUID screened = insertTransfer("SCREENING");
        UUID next = insertTransfer("SCREENING");
        String eventId = hasId ? UUID.randomUUID().toString() : null;
        ProducerRecord<String, byte[]> result =
                FraudResultTestPayloads.record(eventId, type, screened, value.apply(screened));

        send(result);
        send(FraudResultTestPayloads.cleared(UUID.randomUUID(), next));
        awaitStatus(next, "POSTED");

        assertDeadLetteredAsSent(screened, result);
        assertThat(statusOf(screened)).isEqualTo("SCREENING");
        assertThat(deliveries).containsEntry(result.key(), 1);
    }

    static class RecordingLedger implements LedgerFundsPort {
        private final List<String> postedTransferIds = new CopyOnWriteArrayList<>();
        private final List<UUID> releasedReservationIds = new CopyOnWriteArrayList<>();

        @Override
        public TransferReservationResult reserveFunds(
                String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            postedTransferIds.add(transferId);
        }

        @Override
        public void releaseReservation(String transferId, UUID reservationId) {
            releasedReservationIds.add(reservationId);
        }
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        RecordingLedger recordingLedger() {
            return new RecordingLedger();
        }

        @Bean
        org.apache.kafka.clients.admin.NewTopic fraudResultsTopic() {
            return TopicBuilder.name(RESULTS_TOPIC).partitions(1).build();
        }

        @Bean
        org.apache.kafka.clients.admin.NewTopic fraudResultsDeadLetterTopic() {
            return TopicBuilder.name(DEAD_LETTER_TOPIC).partitions(1).build();
        }
    }
}
