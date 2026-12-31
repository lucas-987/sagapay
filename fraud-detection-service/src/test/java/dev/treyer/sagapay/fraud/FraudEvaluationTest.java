package dev.treyer.sagapay.fraud;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.fraud.application.port.in.EvaluateTransferUseCase;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class FraudEvaluationTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private static final String TOPIC = "payments.transfers";
    private static final String DEAD_LETTER_TOPIC = "payments.transfers.DLT";
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Autowired
    private KafkaContainer kafkaContainer;

    private DefaultKafkaProducerFactory<String, byte[]> producerFactory;
    private KafkaTemplate<String, byte[]> kafka;

    @Autowired
    private ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private EvaluateTransferUseCase evaluation;

    @Autowired
    private DefaultErrorHandler errorHandler;

    private final List<String> failedDeliveries = new CopyOnWriteArrayList<>();
    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();

    @BeforeEach
    void openProducer() {
        producerFactory = TransferEventTestPayloads.producerFactory(kafkaContainer);
        kafka = new KafkaTemplate<>(producerFactory);
    }

    @AfterEach
    void closeProducer() {
        producerFactory.destroy();
    }

    @BeforeEach
    void recordFailedDeliveries() {
        errorHandler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception exception, int deliveryAttempt) {
                failedDeliveries.add(record.key() + " attempt " + deliveryAttempt);
            }
        });
    }

    private ProducerRecord<String, byte[]> event(
            String eventId, String eventName, UUID transfer, UUID to, String amount) {
        return TransferEventTestPayloads.record(
                sender.toString(),
                eventId,
                eventName + ".v1",
                TransferEventTestPayloads.encode(eventName, transfer, sender, to, amount));
    }

    private void send(ProducerRecord<String, byte[]> record) {
        kafka.send(record).join();
    }

    private void sendReserved(String eventId, UUID transfer, UUID to, String amount) {
        send(event(eventId, "FundsReserved", transfer, to, amount));
    }

    private void sendPosted(UUID transfer, UUID to) {
        send(event(UUID.randomUUID().toString(), "TransferPosted", transfer, to, "20.00"));
    }

    private long transfersCountedFor(UUID senderId) {
        return redis.opsForZSet().zCard("vel:" + senderId);
    }

    private Set<String> transferIdsCountedFor(UUID senderId) {
        return redis.opsForZSet().range("vel:" + senderId, 0, -1);
    }

    private int countOf(String table, String column, String value) {
        return jdbc.queryForObject(
                "select count(*) from " + table + " where " + column + " = cast(? as uuid)", Integer.class, value);
    }

    private int processedEvents() {
        return jdbc.queryForObject("select count(*) from processed_events", Integer.class);
    }

    private int outboxRows() {
        return jdbc.queryForObject("select count(*) from outbox", Integer.class);
    }

    private void awaitResultFor(UUID transfer) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(countOf("outbox", "aggregate_id", transfer.toString()))
                        .isGreaterThanOrEqualTo(1));
    }

    /** The history is written after the decision is committed, so the outbox row does not prove it. */
    private void awaitCounted(UUID transfer) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(transferIdsCountedFor(sender)).contains(transfer.toString()));
    }

    private String outboxEventTypeOf(UUID transfer) {
        return jdbc.queryForObject("select event_type from outbox where aggregate_id = ?", String.class, transfer);
    }

    private List<String> reasonsOf(UUID transfer) {
        byte[] payload =
                jdbc.queryForObject("select payload from outbox where aggregate_id = ?", byte[].class, transfer);
        return switch (FraudResultTestPayloads.decode(payload)) {
            case TransferCleared cleared ->
                cleared.getReasons().stream().map(Enum::name).toList();
            case TransferFlagged flagged ->
                flagged.getReasons().stream().map(Enum::name).toList();
            default -> throw new IllegalStateException("not a fraud result");
        };
    }

    @Test
    @Tag("M3-S13")
    @DisplayName("A flagged transfer opens one fraud case")
    void flaggedTransferOpensOneFraudCase() {
        UUID transfer = UUID.randomUUID();

        sendReserved(UUID.randomUUID().toString(), transfer, recipient, "500.00");
        awaitResultFor(transfer);

        List<Map<String, Object>> cases = jdbc.queryForList(
                "select status, transfer_outcome, score::text as score, array_to_string(reasons, ',') as reasons"
                        + " from fraud_cases where transfer_id = ?",
                transfer);
        assertThat(cases).hasSize(1);
        Map<String, Object> flagged = cases.getFirst();
        assertThat(flagged.get("status")).isEqualTo("OPEN");
        assertThat(flagged.get("transfer_outcome")).isNull();
        assertThat(flagged.get("score")).isEqualTo("0.7000");
        assertThat(flagged.get("reasons")).isEqualTo("NEW_RECIPIENT,AMOUNT_ROUND");
        assertThat(outboxEventTypeOf(transfer)).isEqualTo("TransferFlagged.v1");
    }

    @Test
    @Tag("M3-S15")
    @DisplayName("The rules see the sender's history before the current transfer")
    void rulesSeeTheHistoryBeforeTheCurrentTransfer() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        sendReserved(UUID.randomUUID().toString(), first, recipient, "20.00");
        sendPosted(first, recipient);
        sendReserved(UUID.randomUUID().toString(), second, recipient, "20.00");
        awaitResultFor(first);
        awaitResultFor(second);

        assertThat(reasonsOf(first)).containsExactly("NEW_RECIPIENT");
        assertThat(reasonsOf(second)).isEmpty();
    }

    @Test
    @Tag("M3-S16")
    @DisplayName("A decision that fails to be stored leaves the sender's history unchanged")
    void failedDecisionLeavesTheHistoryUnchanged() {
        UUID transfer = UUID.randomUUID();
        UUID otherRecipient = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        redis.opsForZSet().add("vel:" + sender, UUID.randomUUID().toString(), System.currentTimeMillis());
        redis.opsForZSet().add("vel:" + sender, UUID.randomUUID().toString(), System.currentTimeMillis());
        redis.opsForSet().add("recipients:" + sender, otherRecipient.toString());
        jdbc.update(
                "insert into fraud_cases (transfer_id, sender_id, amount, currency, score, reasons)"
                        + " values (?, ?, 1, 'EUR', 0.5, array['VELOCITY'])",
                transfer,
                sender);

        assertThatThrownBy(() -> evaluation.evaluateTransfer(new TransferWithReservedFunds(
                        eventId, transfer, sender, recipient, Money.newInstance("500.00", "EUR"))))
                .isInstanceOf(DuplicateKeyException.class);

        assertThat(countOf("processed_events", "event_id", eventId.toString())).isZero();
        assertThat(countOf("outbox", "aggregate_id", transfer.toString())).isZero();
        assertThat(transfersCountedFor(sender)).isEqualTo(2);
        assertThat(redis.opsForSet().members("recipients:" + sender)).containsExactly(otherRecipient.toString());
    }

    @Test
    @Tag("M3-S17")
    @DisplayName("An unreadable transfer event is set aside without blocking the next ones")
    void unreadableEventIsSetAsideWithoutBlockingTheNextOnes() {
        UUID transfer = UUID.randomUUID();
        int partitionPastTheDeadLetterTopic = 3;
        byte[] notAvro = "{not json".getBytes(StandardCharsets.UTF_8);
        String eventId = UUID.randomUUID().toString();
        ProducerRecord<String, byte[]> unreadable = new ProducerRecord<>(
                TOPIC,
                partitionPastTheDeadLetterTopic,
                sender.toString(),
                notAvro,
                TransferEventTestPayloads.record(sender.toString(), eventId, "FundsReserved.v1", notAvro)
                        .headers());
        send(unreadable);
        send(new ProducerRecord<>(
                TOPIC,
                partitionPastTheDeadLetterTopic,
                sender.toString(),
                TransferEventTestPayloads.encode("FundsReserved", transfer, sender, recipient, "20.00"),
                TransferEventTestPayloads.record(
                                sender.toString(), UUID.randomUUID().toString(), "FundsReserved.v1", null)
                        .headers()));

        awaitResultFor(transfer);

        List<ConsumerRecord<String, byte[]>> deadLetters = deadLettersOf(sender.toString());
        assertThat(deadLetters).hasSize(1);
        assertThat(deadLetters.getFirst().value()).isEqualTo(notAvro);
        assertThat(headerOf(deadLetters.getFirst(), "ce_id")).isEqualTo(eventId);
        assertThat(headerOf(deadLetters.getFirst(), "ce_type")).isEqualTo("FundsReserved.v1");
        assertThat(outboxEventTypeOf(transfer)).isEqualTo("TransferCleared.v1");
    }

    private static String headerOf(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    static Stream<Arguments> unusableReservations() {
        byte[] reservation = TransferEventTestPayloads.encode(
                "FundsReserved", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "20.00");
        byte[] unknownSchema = reservation.clone();
        unknownSchema[1] = 0x7f;
        byte[] notAvro = "not avro".getBytes(StandardCharsets.UTF_8);
        String id = UUID.randomUUID().toString();
        return Stream.of(
                Arguments.argumentSet("no type header", id, null, reservation),
                Arguments.argumentSet("no id header", null, "FundsReserved.v1", reservation),
                Arguments.argumentSet("bytes that are not Avro", id, "FundsReserved.v1", notAvro),
                Arguments.argumentSet("an unknown schema identifier", id, "FundsReserved.v1", unknownSchema),
                Arguments.argumentSet(
                        "a record that is not the event its type names", id, "TransferPosted.v1", reservation));
    }

    @ParameterizedTest
    @MethodSource("unusableReservations")
    @DisplayName("A record that cannot be read goes to the dead letters at its first failure, as it arrived")
    void anUnusableRecordIsDeadLetteredAsItArrived(String eventId, String type, byte[] value) {
        int outboxBefore = outboxRows();

        send(TransferEventTestPayloads.record(sender.toString(), eventId, type, value));

        List<ConsumerRecord<String, byte[]>> deadLetters = deadLettersOf(sender.toString());
        assertThat(deadLetters).hasSize(1);
        assertThat(deadLetters.getFirst().value()).isEqualTo(value);
        assertThat(headerOf(deadLetters.getFirst(), "ce_id")).isEqualTo(eventId);
        assertThat(headerOf(deadLetters.getFirst(), "ce_type")).isEqualTo(type);
        assertThat(failedDeliveries).containsExactly(sender + " attempt 1");
        assertThat(outboxRows()).isEqualTo(outboxBefore);
    }

    @Test
    @Tag("M3-S18")
    @DisplayName("Transfer events other than a reservation are ignored by fraud")
    void eventsOtherThanAReservationAreIgnored() {
        UUID ignoredRecipient = UUID.randomUUID();
        Map<String, UUID> ignored = new LinkedHashMap<>();
        for (String type :
                List.of("TransferInitiated.v1", "TransferFailed.v1", "TransferTeleported.v1", "FundsReserved.v2")) {
            String eventId = UUID.randomUUID().toString();
            UUID transfer = UUID.randomUUID();
            ignored.put(eventId, transfer);
            send(TransferEventTestPayloads.record(
                    sender.toString(),
                    eventId,
                    type,
                    TransferEventTestPayloads.encode("FundsReserved", transfer, sender, ignoredRecipient, "500.00")));
        }
        UUID reserved = UUID.randomUUID();
        sendReserved(UUID.randomUUID().toString(), reserved, recipient, "20.00");

        awaitResultFor(reserved);
        awaitCounted(reserved);

        for (Map.Entry<String, UUID> e : ignored.entrySet()) {
            assertThat(countOf("processed_events", "event_id", e.getKey())).isZero();
            assertThat(countOf("outbox", "aggregate_id", e.getValue().toString()))
                    .isZero();
            assertThat(countOf("fraud_cases", "transfer_id", e.getValue().toString()))
                    .isZero();
        }
        assertThat(transferIdsCountedFor(sender)).containsExactly(reserved.toString());
        assertThat(redis.opsForSet().members("recipients:" + sender)).isEmpty();
    }

    @Test
    @DisplayName("A TransferBlocked event is acknowledged by fraud with no write and no counter change")
    void aTransferBlockedEventIsAcknowledgedWithoutAnyEffect() {
        String blockedEventId = UUID.randomUUID().toString();
        UUID blocked = UUID.randomUUID();
        send(event(blockedEventId, "TransferBlocked", blocked, recipient, "500.00"));
        UUID reserved = UUID.randomUUID();
        sendReserved(UUID.randomUUID().toString(), reserved, recipient, "20.00");

        awaitResultFor(reserved);
        awaitCounted(reserved);

        assertThat(countOf("processed_events", "event_id", blockedEventId)).isZero();
        assertThat(countOf("outbox", "aggregate_id", blocked.toString())).isZero();
        assertThat(countOf("fraud_cases", "transfer_id", blocked.toString())).isZero();
        assertThat(transferIdsCountedFor(sender)).containsExactly(reserved.toString());
        assertThat(redis.opsForSet().members("recipients:" + sender)).isEmpty();
        assertThat(failedDeliveries).isEmpty();
    }

    @Test
    @DisplayName("A failing evaluation is retried three times, then set aside as dead letter")
    void aFailingEvaluationIsRetriedThreeTimesThenDeadLettered() {
        UUID transfer = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();
        jdbc.update(
                "insert into fraud_cases (transfer_id, sender_id, amount, currency, score, reasons)"
                        + " values (?, ?, 1, 'EUR', 0.5, array['VELOCITY'])",
                transfer,
                sender);

        sendReserved(eventId, transfer, recipient, "500.00");
        List<ConsumerRecord<String, byte[]>> deadLetters = deadLettersOf(sender.toString());

        assertThat(deadLetters).hasSize(1);
        String key = sender.toString();
        assertThat(failedDeliveries)
                .containsExactly(key + " attempt 1", key + " attempt 2", key + " attempt 3", key + " attempt 4");
        assertThat(countOf("processed_events", "event_id", eventId)).isZero();
    }

    @Test
    @DisplayName("A reservation with an invalid amount goes to the dead letters at its first failure")
    void aReservationWithAnInvalidAmountIsDeadLetteredWithoutBeingRetried() {
        UUID transfer = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();

        sendReserved(eventId, transfer, recipient, "1e3");

        List<ConsumerRecord<String, byte[]>> deadLetters = deadLettersOf(sender.toString());
        assertThat(deadLetters).hasSize(1);
        assertThat(deadLetters.getFirst().value())
                .isEqualTo(TransferEventTestPayloads.encode("FundsReserved", transfer, sender, recipient, "1e3"));
        assertThat(failedDeliveries).containsExactly(sender + " attempt 1");
        assertThat(countOf("processed_events", "event_id", eventId)).isZero();
    }

    @Test
    @DisplayName("A record with no value goes to the dead letters at its first delivery")
    void aTombstoneIsDeadLetteredAtOnceAndTheNextReservationIsEvaluated() {
        UUID transfer = UUID.randomUUID();
        int processedBefore = processedEvents();
        int outboxBefore = outboxRows();
        send(TransferEventTestPayloads.record(
                sender.toString(), UUID.randomUUID().toString(), "FundsReserved.v1", null));
        sendReserved(UUID.randomUUID().toString(), transfer, recipient, "20.00");

        List<ConsumerRecord<String, byte[]>> deadLetters = deadLettersOf(sender.toString());
        awaitResultFor(transfer);

        assertThat(deadLetters).hasSize(1);
        assertThat(deadLetters.getFirst().value()).isNull();
        assertThat(failedDeliveries).containsExactly(sender + " attempt 1");
        assertThat(processedEvents()).isEqualTo(processedBefore + 1);
        assertThat(outboxRows()).isEqualTo(outboxBefore + 1);
        assertThat(outboxEventTypeOf(transfer)).isEqualTo("TransferCleared.v1");
    }

    @Test
    @DisplayName("The same FundsReserved delivered at the same time is evaluated once")
    void sameEventEvaluatedConcurrentlyIsEvaluatedOnce() throws Exception {
        UUID transfer = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();
        TransferWithReservedFunds reserved = new TransferWithReservedFunds(
                UUID.fromString(eventId), transfer, sender, recipient, Money.newInstance("500.00", "EUR"));
        CyclicBarrier bothReady = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> deliveries = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                deliveries.add(threads.submit(() -> {
                    bothReady.await();
                    evaluation.evaluateTransfer(reserved);
                    return null;
                }));
            }
            for (Future<?> delivery : deliveries) {
                delivery.get();
            }
        } finally {
            threads.shutdown();
        }

        assertThat(countOf("outbox", "aggregate_id", transfer.toString())).isEqualTo(1);
        assertThat(countOf("fraud_cases", "transfer_id", transfer.toString())).isEqualTo(1);
        assertThat(countOf("processed_events", "event_id", eventId)).isEqualTo(1);
        assertThat(transfersCountedFor(sender)).isEqualTo(1);
        assertThat(redis.opsForSet().members("recipients:" + sender)).isEmpty();
    }

    @Test
    @DisplayName("The same FundsReserved delivered twice is evaluated once")
    void sameEventDeliveredTwiceIsEvaluatedOnce() {
        UUID transfer = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();

        sendReserved(eventId, transfer, recipient, "500.00");
        sendReserved(eventId, transfer, recipient, "500.00");
        sendReserved(UUID.randomUUID().toString(), next, recipient, "20.00");
        awaitResultFor(next);
        awaitCounted(next);

        assertThat(countOf("outbox", "aggregate_id", transfer.toString())).isEqualTo(1);
        assertThat(countOf("fraud_cases", "transfer_id", transfer.toString())).isEqualTo(1);
        assertThat(countOf("processed_events", "event_id", eventId)).isEqualTo(1);
        assertThat(transferIdsCountedFor(sender)).containsExactlyInAnyOrder(transfer.toString(), next.toString());
        assertThat(redis.opsForSet().members("recipients:" + sender)).isEmpty();
    }

    @Test
    @Tag("M3-S44")
    @DisplayName("A blocked transfer left to expire does not make its recipient known")
    void aTransferThatWasNotPostedLeavesItsRecipientNew() {
        UUID blocked = UUID.randomUUID();
        UUID sentAgain = UUID.randomUUID();

        sendReserved(UUID.randomUUID().toString(), blocked, recipient, "500.00");
        awaitResultFor(blocked);
        sendReserved(UUID.randomUUID().toString(), sentAgain, recipient, "500.00");
        awaitResultFor(sentAgain);

        assertThat(outboxEventTypeOf(blocked)).isEqualTo("TransferFlagged.v1");
        assertThat(outboxEventTypeOf(sentAgain)).isEqualTo("TransferFlagged.v1");
        assertThat(reasonsOf(sentAgain)).containsExactly("NEW_RECIPIENT", "AMOUNT_ROUND");
    }

    @Test
    @Tag("M3-S45")
    @DisplayName("A recipient becomes known once a transfer to it is posted")
    void aPostedTransferMakesItsRecipientKnown() {
        UUID paid = UUID.randomUUID();
        UUID next = UUID.randomUUID();

        sendPosted(paid, recipient);
        sendReserved(UUID.randomUUID().toString(), next, recipient, "500.00");
        awaitResultFor(next);

        assertThat(outboxEventTypeOf(next)).isEqualTo("TransferCleared.v1");
        assertThat(reasonsOf(next)).containsExactly("AMOUNT_ROUND");
        assertThat(countOf("processed_events", "event_id", paid.toString())).isZero();
    }

    private Optional<JsonNode> decisionLineOf(CapturedOutput output, UUID transfer) {
        return output.getOut()
                .lines()
                .filter(line -> line.contains("fraud decision stored") && line.contains(transfer.toString()))
                .findFirst()
                .map(jsonMapper::readTree);
    }

    @Test
    void aStoredDecisionIsLoggedAsAJsonLineOfTheService(CapturedOutput output) {
        UUID transfer = UUID.randomUUID();

        sendReserved(UUID.randomUUID().toString(), transfer, recipient, "500.00");
        JsonNode line = await().atMost(PATIENCE)
                .until(() -> decisionLineOf(output, transfer), Optional::isPresent)
                .orElseThrow();

        assertThat(line.get("level").asString()).isEqualTo("INFO");
        assertThat(line.get("service").asString()).isEqualTo("fraud-detection-service");
        assertThat(line.get("transfer.id").asString()).isEqualTo(transfer.toString());
        assertThat(line.get("fraud.decision").asString()).isEqualTo("FLAGGED");
        assertThat(line.get("fraud.score").decimalValue()).isEqualByComparingTo(new BigDecimal("0.70"));
    }

    private List<ConsumerRecord<String, byte[]>> deadLettersOf(String key) {
        Map<String, Object> props = new HashMap<>(consumerFactory.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer =
                new KafkaConsumer<>(props, new StringDeserializer(), new ByteArrayDeserializer())) {
            consumer.assign(consumer.partitionsFor(DEAD_LETTER_TOPIC).stream()
                    .map(i -> new TopicPartition(DEAD_LETTER_TOPIC, i.partition()))
                    .toList());
            await().atMost(PATIENCE).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(r -> {
                    if (key.equals(r.key())) {
                        found.add(r);
                    }
                });
                return !found.isEmpty();
            });
        }
        return found;
    }
}
