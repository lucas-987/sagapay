package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FraudResultPayloadMapperTest {

    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant AT = Instant.parse("2026-03-01T10:15:30.123400Z");

    @Test
    @DisplayName("A cleared transfer maps to the TransferCleared record with its score, reasons and model version")
    void aClearedTransferMapsToItsRecord() {
        OutgoingFraudResultEvent cleared = new OutgoingFraudResultEvent.TransferCleared(
                TRANSFER, SENDER, new BigDecimal("0.40"), List.of(FraudRule.VELOCITY), "rules-v1", AT);

        assertThat(FraudResultPayloadMapper.payloadFromOutgoingFraudResultEvent(cleared))
                .isEqualTo(new TransferCleared(TRANSFER, SENDER, 0.4, List.of(ScreeningRule.VELOCITY), "rules-v1", AT));
    }

    @Test
    @DisplayName("A flagged transfer maps to the TransferFlagged record with its reasons in the order they fired")
    void aFlaggedTransferMapsToItsRecord() {
        OutgoingFraudResultEvent flagged = new OutgoingFraudResultEvent.TransferFlagged(
                TRANSFER,
                SENDER,
                new BigDecimal("0.7000"),
                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                "rules-v1",
                AT);

        assertThat(FraudResultPayloadMapper.payloadFromOutgoingFraudResultEvent(flagged))
                .isEqualTo(new TransferFlagged(
                        TRANSFER,
                        SENDER,
                        0.7,
                        List.of(ScreeningRule.NEW_RECIPIENT, ScreeningRule.AMOUNT_ROUND),
                        "rules-v1",
                        AT));
    }

    @Test
    @DisplayName("A result without reasons maps to a record with an empty list")
    void aResultWithoutReasonsHasAnEmptyList() {
        OutgoingFraudResultEvent cleared = new OutgoingFraudResultEvent.TransferCleared(
                TRANSFER, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT);

        assertThat(FraudResultPayloadMapper.payloadFromOutgoingFraudResultEvent(cleared))
                .isEqualTo(new TransferCleared(TRANSFER, SENDER, 0.0, List.of(), "rules-v1", AT));
    }

    @ParameterizedTest
    @EnumSource(FraudRule.class)
    @DisplayName("Every rule of the screening has its symbol in the schema")
    void everyRuleHasItsSymbol(FraudRule rule) {
        OutgoingFraudResultEvent cleared = new OutgoingFraudResultEvent.TransferCleared(
                TRANSFER, SENDER, BigDecimal.ZERO, List.of(rule), "rules-v1", AT);

        SpecificRecord payload = FraudResultPayloadMapper.payloadFromOutgoingFraudResultEvent(cleared);

        assertThat(((TransferCleared) payload).getReasons())
                .extracting(Enum::name)
                .containsExactly(rule.name());
    }
}
