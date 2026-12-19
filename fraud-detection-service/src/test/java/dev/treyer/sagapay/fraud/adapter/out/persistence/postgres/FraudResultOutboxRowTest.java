package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class FraudResultOutboxRowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant AT = Instant.parse("2026-03-01T10:15:30Z");
    private static final String FIELDS = "\"transferId\":\"44444444-4444-4444-4444-444444444444\","
            + "\"senderId\":\"11111111-1111-1111-1111-111111111111\"";

    static Stream<Arguments> events() {
        return Stream.of(
                Arguments.argumentSet(
                        "TransferCleared",
                        new OutgoingFraudResultEvent.TransferCleared(
                                TRANSFER, SENDER, new BigDecimal("0.40"), List.of(FraudRule.VELOCITY), "rules-v1", AT),
                        "TransferCleared",
                        "{" + FIELDS + ",\"decision\":\"CLEARED\",\"score\":0.40,\"reasons\":[\"VELOCITY\"],"
                                + "\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30Z\"}"),
                Arguments.argumentSet(
                        "TransferFlagged",
                        new OutgoingFraudResultEvent.TransferFlagged(
                                TRANSFER,
                                SENDER,
                                new BigDecimal("0.70"),
                                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                                "rules-v1",
                                AT),
                        "TransferFlagged",
                        "{" + FIELDS + ",\"decision\":\"FLAGGED\",\"score\":0.70,"
                                + "\"reasons\":[\"NEW_RECIPIENT\",\"AMOUNT_ROUND\"],"
                                + "\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30Z\"}"));
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("A fraud result is written as one outbox row of the transfer, under its event name, with its payload")
    void aResultIsWrittenAsOneRow(OutgoingFraudResultEvent event, String eventType, String payload) {
        FraudResultOutboxRow row = FraudResultOutboxRow.fromOutgoingFraudResultEvent(event, JSON, Optional.empty());

        assertThat(row.getId()).isNotNull();
        assertThat(row)
                .extracting(
                        FraudResultOutboxRow::getAggregateType,
                        FraudResultOutboxRow::getAggregateId,
                        FraudResultOutboxRow::getEventType,
                        FraudResultOutboxRow::getPayload)
                .containsExactly("Transfer", TRANSFER, eventType, payload);
    }

    @Test
    @DisplayName("Each row gets an id of its own, the CloudEvent id of its publication")
    void eachRowGetsAnIdOfItsOwn() {
        OutgoingFraudResultEvent event = new OutgoingFraudResultEvent.TransferCleared(
                TRANSFER, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT);

        FraudResultOutboxRow first = FraudResultOutboxRow.fromOutgoingFraudResultEvent(event, JSON, Optional.empty());
        FraudResultOutboxRow second = FraudResultOutboxRow.fromOutgoingFraudResultEvent(event, JSON, Optional.empty());

        assertThat(first.getId()).isNotNull().isNotEqualTo(second.getId());
    }

    @Test
    @DisplayName("The traceparent current when the result is written is stored in the headers of its row")
    void theCurrentTraceparentIsStoredInTheHeaders() {
        OutgoingFraudResultEvent event = new OutgoingFraudResultEvent.TransferCleared(
                TRANSFER, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT);
        Traceparent current = Traceparent.newInstance("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7", true);

        FraudResultOutboxRow row = FraudResultOutboxRow.fromOutgoingFraudResultEvent(event, JSON, Optional.of(current));

        assertThat(row.getHeaders())
                .isEqualTo("{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\"}");
    }

    @Test
    @DisplayName("A result written outside any trace has empty headers")
    void aResultWrittenOutsideAnyTraceHasEmptyHeaders() {
        OutgoingFraudResultEvent event = new OutgoingFraudResultEvent.TransferCleared(
                TRANSFER, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT);

        assertThat(FraudResultOutboxRow.fromOutgoingFraudResultEvent(event, JSON, Optional.empty())
                        .getHeaders())
                .isEqualTo("{}");
    }
}
