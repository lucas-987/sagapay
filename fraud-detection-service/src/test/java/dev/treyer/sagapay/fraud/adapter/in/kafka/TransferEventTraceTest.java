package dev.treyer.sagapay.fraud.adapter.in.kafka;

import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import dev.treyer.sagapay.fraud.TransferEventTestPayloads;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The screening of a transfer event writes its result to the outbox in the trace it runs in, so the
 * trace stored with that row is the trace the listener continued.
 */
@AutoConfigureTracing
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class TransferEventTraceTest {

    private static final String DEAD_LETTER_TOPIC = "payments.transfers.DLT";
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID sender = UUID.randomUUID();

    private static Consumer<ProducerRecord<String, byte[]>> traceparent(String value) {
        return record ->
                record.headers().add("traceparent", value == null ? null : value.getBytes(StandardCharsets.UTF_8));
    }

    private static Stream<Arguments> transferEventsWithoutAUsableTraceparent() {
        return Stream.of(
                arguments("no traceparent header", (Consumer<ProducerRecord<String, byte[]>>) record -> {}),
                arguments("a malformed traceparent header", traceparent("not-a-traceparent")),
                // What the connector publishes for a row stored outside any trace.
                arguments("a traceparent header that has no value", traceparent(null)));
    }

    private UUID sendReserved(Consumer<ProducerRecord<String, byte[]>> setTraceparent) {
        UUID transfer = UUID.randomUUID();
        ProducerRecord<String, byte[]> record = TransferEventTestPayloads.record(
                sender.toString(),
                UUID.randomUUID().toString(),
                "FundsReserved.v1",
                TransferEventTestPayloads.encode("FundsReserved", transfer, sender, UUID.randomUUID(), "20.00"));
        setTraceparent.accept(record);
        DefaultKafkaProducerFactory<String, byte[]> producerFactory =
                TransferEventTestPayloads.producerFactory(kafkaContainer);
        try {
            new KafkaTemplate<>(producerFactory).send(record).join();
        } finally {
            producerFactory.destroy();
        }
        return transfer;
    }

    /** The trace stored with the one result row of the transfer, once the transfer is screened. */
    private String storedTraceparentOf(UUID transfer) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "select count(*) from outbox where aggregate_id = ?", Integer.class, transfer))
                        .isEqualTo(1));
        return jdbc.queryForObject("select traceparent from outbox where aggregate_id = ?", String.class, transfer);
    }

    /** Held over a window after the first result: a redelivery comes after the first processing. */
    private void assertScreenedOnceAndNotDeadLettered(UUID transfer) {
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(jdbc.queryForObject(
                            "select count(*) from outbox where aggregate_id = ?", Integer.class, transfer))
                    .isEqualTo(1);
            assertThat(deadLetteredKeys()).doesNotContain(sender.toString());
        });
    }

    private List<String> deadLetteredKeys() {
        Map<String, Object> props = new HashMap<>(consumerFactory.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        List<String> keys = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer =
                new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(DEAD_LETTER_TOPIC).stream()
                    .map(info -> new TopicPartition(DEAD_LETTER_TOPIC, info.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(p -> consumer.position(p) < end.get(p))) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    keys.add(record.key());
                }
            }
        }
        return keys;
    }

    @Test
    @DisplayName("A transfer event is screened in the trace of its traceparent header")
    void aTransferEventIsScreenedInTheTraceOfItsHeader() {
        UUID transfer = sendReserved(traceparent("00-" + TRACE_ID + "-00f067aa0ba902b7-01"));

        assertThat(storedTraceparentOf(transfer)).startsWith("00-" + TRACE_ID + "-");
    }

    @ParameterizedTest(name = "A transfer event with {0} is screened once, in a new trace")
    @MethodSource("transferEventsWithoutAUsableTraceparent")
    void aTransferEventWithoutAUsableTraceparentIsScreenedOnceInANewTrace(
            String header, Consumer<ProducerRecord<String, byte[]>> setTraceparent) {
        UUID transfer = sendReserved(setTraceparent);

        assertThat(storedTraceparentOf(transfer)).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
        assertScreenedOnceAndNotDeadLettered(transfer);
    }
}
