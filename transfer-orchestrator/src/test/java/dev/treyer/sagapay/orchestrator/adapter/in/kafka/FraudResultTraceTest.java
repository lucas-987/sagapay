package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.orchestrator.FraudResultTestPayloads;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Applying a screening result enqueues the posted transfer in the trace it runs in, so the trace
 * stored with that row is the trace the listener continued.
 */
@AutoConfigureTracing
@Import({TestcontainersConfiguration.class, FraudResultTraceTest.TestBeans.class})
// Only the listener may move the transfers.
@TestPropertySource(properties = "saga.resumption.interval-ms=3600000")
@SpringBootTest
class FraudResultTraceTest {

    private static final String RESULTS_TOPIC = "payments.fraud.results";
    private static final String DEAD_LETTER_TOPIC = "payments.fraud.results.DLT";
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Autowired
    private KafkaTemplate<String, byte[]> kafka;

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    private UUID insertScreeningTransfer() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, reservation_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                "SCREENING",
                UUID.randomUUID());
        return id;
    }

    private static Consumer<ProducerRecord<String, byte[]>> traceparent(String value) {
        return record ->
                record.headers().add("traceparent", value == null ? null : value.getBytes(StandardCharsets.UTF_8));
    }

    private static Stream<Arguments> resultsWithoutAUsableTraceparent() {
        return Stream.of(
                arguments("no traceparent header", (Consumer<ProducerRecord<String, byte[]>>) record -> {}),
                arguments("a malformed traceparent header", traceparent("not-a-traceparent")),
                // What the connector publishes for a row stored outside any trace.
                arguments("a traceparent header that has no value", traceparent(null)));
    }

    private void sendCleared(UUID transferId, Consumer<ProducerRecord<String, byte[]>> setTraceparent) {
        ProducerRecord<String, byte[]> record = FraudResultTestPayloads.cleared(UUID.randomUUID(), transferId);
        setTraceparent.accept(record);
        kafka.send(record).join();
    }

    /** The trace stored with the posted event of the transfer, once the transfer is posted. */
    private String storedTraceparentOfPosting(UUID transferId) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                                "select status::text from transfers where id = ?", String.class, transferId))
                        .isEqualTo("POSTED"));
        return jdbcTemplate.queryForObject(
                "select traceparent from outbox where aggregate_id = ? and event_type = 'TransferPosted.v1'",
                String.class,
                transferId);
    }

    /** Held over a window after the first result: a redelivery comes after the first processing. */
    private void assertAppliedOnceAndNotDeadLettered(UUID transferId) {
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(jdbcTemplate.queryForObject(
                            "select count(*) from outbox where aggregate_id = ? and event_type = 'TransferPosted.v1'",
                            Integer.class,
                            transferId))
                    .isEqualTo(1);
            assertThat(deadLetteredKeys()).doesNotContain(transferId.toString());
        });
    }

    private List<String> deadLetteredKeys() {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                kafkaContainer.getBootstrapServers(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                "earliest");
        List<String> values = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer =
                new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            TopicPartition partition = new TopicPartition(DEAD_LETTER_TOPIC, 0);
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            long end = consumer.endOffsets(List.of(partition)).get(partition);
            while (consumer.position(partition) < end) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    values.add(record.key());
                }
            }
        }
        return values;
    }

    @Test
    @DisplayName("A screening result is applied in the trace of its traceparent header")
    void aResultIsAppliedInTheTraceOfItsHeader() {
        UUID transferId = insertScreeningTransfer();

        sendCleared(transferId, traceparent("00-" + TRACE_ID + "-00f067aa0ba902b7-01"));

        assertThat(storedTraceparentOfPosting(transferId)).startsWith("00-" + TRACE_ID + "-");
    }

    @ParameterizedTest(name = "A screening result with {0} is applied once, in a new trace")
    @MethodSource("resultsWithoutAUsableTraceparent")
    void aResultWithoutAUsableTraceparentIsAppliedOnceInANewTrace(
            String header, Consumer<ProducerRecord<String, byte[]>> setTraceparent) {
        UUID transferId = insertScreeningTransfer();

        sendCleared(transferId, setTraceparent);

        assertThat(storedTraceparentOfPosting(transferId)).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
        assertAppliedOnceAndNotDeadLettered(transferId);
    }

    @TestConfiguration
    static class TestBeans {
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
