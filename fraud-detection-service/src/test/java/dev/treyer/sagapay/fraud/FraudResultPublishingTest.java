package dev.treyer.sagapay.fraud;

import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class FraudResultPublishingTest {

    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Autowired
    private KafkaContainer kafkaContainer;

    @Autowired
    private ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();

    private void sendReserved(String eventId, UUID transfer, String amount) {
        DefaultKafkaProducerFactory<String, byte[]> producerFactory =
                TransferEventTestPayloads.producerFactory(kafkaContainer);
        try {
            new KafkaTemplate<>(producerFactory)
                    .send(TransferEventTestPayloads.record(
                            sender.toString(),
                            eventId,
                            "FundsReserved.v1",
                            TransferEventTestPayloads.encode("FundsReserved", transfer, sender, recipient, amount)))
                    .join();
        } finally {
            producerFactory.destroy();
        }
    }

    private void awaitPublished(UUID transfer) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(jdbc.queryForList(
                                "select published_at is not null from outbox where aggregate_id = ?",
                                Boolean.class,
                                transfer))
                        .containsExactly(true));
    }

    private Set<String> transferIdsCountedFor(UUID senderId) {
        return redis.opsForZSet().range("vel:" + senderId, 0, -1);
    }

    /** The history is written after the decision is committed, so a published result does not prove it. */
    private void awaitCounted(UUID transfer) {
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(transferIdsCountedFor(sender)).contains(transfer.toString()));
    }

    private int count(String table, String column, UUID value) {
        return jdbc.queryForObject(
                "select count(*) from " + table + " where " + column + " = cast(? as uuid)",
                Integer.class,
                value.toString());
    }

    @Test
    @Tag("M3-S12")
    @DisplayName("A reserved transfer gets exactly one fraud result")
    void reservedTransferGetsExactlyOneFraudResult() {
        UUID transfer = UUID.randomUUID();

        sendReserved(UUID.randomUUID().toString(), transfer, "500.00");
        awaitPublished(transfer);

        List<ConsumerRecord<String, byte[]>> records =
                FraudResultsTopic.recordsKeyedBy(consumerFactory, transfer.toString());
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().key()).isEqualTo(transfer.toString());
        assertThat(CloudEventHeaders.findHeaderValue(records.getFirst().headers(), CloudEventHeaders.TYPE))
                .contains("TransferFlagged.v1");
        TransferFlagged result = (TransferFlagged)
                FraudResultTestPayloads.decode(records.getFirst().value());
        assertThat(result)
                .isEqualTo(new TransferFlagged(
                        transfer,
                        sender,
                        0.7,
                        List.of(
                                dev.treyer.sagapay.fraud.v1.ScreeningRule.NEW_RECIPIENT,
                                dev.treyer.sagapay.fraud.v1.ScreeningRule.AMOUNT_ROUND),
                        "rules-v1",
                        result.getTs()));
    }

    @Test
    @Tag("M3-S14")
    @DisplayName("A reserved transfer delivered twice is screened once")
    void reservedTransferDeliveredTwiceIsScreenedOnce() {
        UUID transfer = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();

        sendReserved(eventId, transfer, "500.00");
        sendReserved(eventId, transfer, "500.00");
        sendReserved(UUID.randomUUID().toString(), next, "20.00");
        awaitPublished(next);
        awaitPublished(transfer);
        awaitCounted(next);

        assertAll(
                () -> assertThat(FraudResultsTopic.recordsKeyedBy(consumerFactory, transfer.toString()))
                        .hasSize(1),
                () -> assertThat(count("fraud_cases", "transfer_id", transfer)).isEqualTo(1),
                () -> assertThat(transferIdsCountedFor(sender))
                        .containsExactlyInAnyOrder(transfer.toString(), next.toString()));
    }
}
