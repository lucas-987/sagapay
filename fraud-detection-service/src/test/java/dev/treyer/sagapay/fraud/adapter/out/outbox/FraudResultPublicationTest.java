package dev.treyer.sagapay.fraud.adapter.out.outbox;

import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.fraud.FraudResultTestPayloads;
import dev.treyer.sagapay.fraud.FraudResultsTopic;
import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// The poll interval is an hour so that the scheduled run never competes with the explicit drain().
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "outbox.poll-interval-ms=3600000")
class FraudResultPublicationTest {

    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    // Finer than the microsecond the record holds.
    private static final Instant DECIDED_AT = Instant.parse("2026-03-01T10:15:30.123456789Z");
    private static final Instant PUBLISHED_AT = Instant.parse("2026-03-01T10:15:30.123456Z");

    @Autowired
    private FraudResultPublishingPort results;

    @Autowired
    private FraudResultOutboxRelayJob relay;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ConsumerFactory<?, ?> consumerFactory;

    private static Arguments result(
            String type, Function<UUID, OutgoingFraudResultEvent> event, Function<UUID, SpecificRecord> expected) {
        return Arguments.argumentSet(type, type, event, expected);
    }

    static Stream<Arguments> results() {
        return Stream.of(
                result(
                        "TransferCleared.v1",
                        transfer -> new OutgoingFraudResultEvent.TransferCleared(
                                transfer, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", DECIDED_AT),
                        transfer -> new TransferCleared(transfer, SENDER, 0.0, List.of(), "rules-v1", PUBLISHED_AT)),
                result(
                        "TransferFlagged.v1",
                        transfer -> new OutgoingFraudResultEvent.TransferFlagged(
                                transfer,
                                SENDER,
                                new BigDecimal("0.7000"),
                                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                                "rules-v1",
                                DECIDED_AT),
                        transfer -> new TransferFlagged(
                                transfer,
                                SENDER,
                                0.7,
                                List.of(
                                        dev.treyer.sagapay.fraud.v1.ScreeningRule.NEW_RECIPIENT,
                                        dev.treyer.sagapay.fraud.v1.ScreeningRule.AMOUNT_ROUND),
                                "rules-v1",
                                PUBLISHED_AT)));
    }

    @ParameterizedTest
    @MethodSource("results")
    @DisplayName("A result reaches Kafka as the bytes and type its outbox row holds")
    void aResultIsPublishedAsItsRowHoldsIt(
            String type, Function<UUID, OutgoingFraudResultEvent> event, Function<UUID, SpecificRecord> expected) {
        UUID transfer = UUID.randomUUID();

        results.enqueue(event.apply(transfer));
        relay.drain();

        Map<String, Object> row =
                jdbc.queryForMap("select id, event_type, payload from outbox where aggregate_id = ?", transfer);
        Instant createdAt = jdbc.queryForObject(
                        "select created_at from outbox where aggregate_id = ?", OffsetDateTime.class, transfer)
                .toInstant();
        List<ConsumerRecord<String, byte[]>> records =
                FraudResultsTopic.recordsKeyedBy(consumerFactory, transfer.toString());
        assertThat(records).hasSize(1);
        ConsumerRecord<String, byte[]> record = records.getFirst();
        assertThat(row.get("event_type")).isEqualTo(type);
        assertThat(record.value()).isEqualTo((byte[]) row.get("payload"));
        assertThat(headerOf(record, CloudEventHeaders.SPEC_VERSION)).isEqualTo("1.0");
        assertThat(headerOf(record, CloudEventHeaders.ID))
                .isEqualTo(row.get("id").toString());
        assertThat(headerOf(record, CloudEventHeaders.SOURCE)).isEqualTo("fraud-detection-service");
        assertThat(headerOf(record, CloudEventHeaders.TYPE)).isEqualTo(type);
        assertThat(headerOf(record, CloudEventHeaders.SUBJECT)).isEqualTo(transfer.toString());
        assertThat(headerOf(record, CloudEventHeaders.TIME)).isEqualTo(createdAt.toString());
        assertThat(FraudResultTestPayloads.decode(record.value())).isEqualTo(expected.apply(transfer));
    }

    private static String headerOf(ConsumerRecord<?, ?> record, String name) {
        return CloudEventHeaders.findHeaderValue(record.headers(), name).orElse(null);
    }
}
