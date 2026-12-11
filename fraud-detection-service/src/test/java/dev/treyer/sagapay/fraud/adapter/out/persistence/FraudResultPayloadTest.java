package dev.treyer.sagapay.fraud.adapter.out.persistence;

import dev.treyer.sagapay.fraud.adapter.out.FraudResultEventType;
import dev.treyer.sagapay.fraud.adapter.out.persistence.FraudResultPayload.TransferClearedPayload;
import dev.treyer.sagapay.fraud.adapter.out.persistence.FraudResultPayload.TransferFlaggedPayload;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferCleared;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferFlagged;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FraudResultPayloadTest {

    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant AT = Instant.parse("2026-03-01T10:15:30Z");

    @Test
    @DisplayName("A cleared transfer maps to the CLEARED decision with its score, reasons and model version")
    void aClearedTransferMapsToTheClearedDecision() {
        TransferCleared cleared = new TransferCleared(
                TRANSFER, SENDER, new BigDecimal("0.40"), List.of(FraudRule.VELOCITY), "rules-v1", AT);

        assertThat(FraudResultPayload.fromOutgoingFraudResultEvent(cleared))
                .isEqualTo(new TransferClearedPayload(
                        TRANSFER, SENDER, new BigDecimal("0.40"), List.of("VELOCITY"), "rules-v1", AT));
    }

    @Test
    @DisplayName("A flagged transfer maps to the FLAGGED decision with its reasons in the order they fired")
    void aFlaggedTransferMapsToTheFlaggedDecision() {
        TransferFlagged flagged = new TransferFlagged(
                TRANSFER,
                SENDER,
                new BigDecimal("0.70"),
                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                "rules-v1",
                AT);

        assertThat(FraudResultPayload.fromOutgoingFraudResultEvent(flagged))
                .isEqualTo(new TransferFlaggedPayload(
                        TRANSFER,
                        SENDER,
                        new BigDecimal("0.70"),
                        List.of("NEW_RECIPIENT", "AMOUNT_ROUND"),
                        "rules-v1",
                        AT));
    }

    @Test
    @DisplayName("Each fraud result is stored under the name of its event")
    void eachFraudResultHasTheTypeOfItsEvent() {
        assertThat(List.of(
                        FraudResultPayload.fromOutgoingFraudResultEvent(new TransferCleared(
                                        TRANSFER, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT))
                                .eventType(),
                        FraudResultPayload.fromOutgoingFraudResultEvent(new TransferFlagged(
                                        TRANSFER, SENDER, BigDecimal.ONE, List.of(FraudRule.VELOCITY), "rules-v1", AT))
                                .eventType()))
                .containsExactly(FraudResultEventType.TRANSFER_CLEARED, FraudResultEventType.TRANSFER_FLAGGED);
    }

    @Test
    @DisplayName("The payload is written with the fields in the order and the form the outbox has always held")
    void thePayloadIsWrittenAsTheOutboxHoldsIt() {
        FraudResultPayload payload = FraudResultPayload.fromOutgoingFraudResultEvent(new TransferFlagged(
                TRANSFER,
                SENDER,
                new BigDecimal("0.7000"),
                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                "rules-v1",
                Instant.parse("2026-03-01T10:15:30.123400Z")));

        assertThat(JsonMapper.builder().build().writeValueAsString(payload))
                .isEqualTo("{\"transferId\":\"44444444-4444-4444-4444-444444444444\","
                        + "\"senderId\":\"11111111-1111-1111-1111-111111111111\",\"decision\":\"FLAGGED\","
                        + "\"score\":0.7000,\"reasons\":[\"NEW_RECIPIENT\",\"AMOUNT_ROUND\"],"
                        + "\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30.123400Z\"}");
    }

    @Test
    @DisplayName("A result without reasons is written with an empty list, not left out")
    void aResultWithoutReasonsHasAnEmptyList() {
        FraudResultPayload payload = FraudResultPayload.fromOutgoingFraudResultEvent(
                new TransferCleared(TRANSFER, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT));

        assertThat(JsonMapper.builder().build().writeValueAsString(payload))
                .isEqualTo("{\"transferId\":\"44444444-4444-4444-4444-444444444444\","
                        + "\"senderId\":\"11111111-1111-1111-1111-111111111111\",\"decision\":\"CLEARED\","
                        + "\"score\":0,\"reasons\":[],\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30Z\"}");
    }
}
