package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TransferEventPayloadMapperTest {

    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final UUID SENDER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");
    private static final UUID RECIPIENT_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005");
    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00.123456Z");
    private static final Transfer TRANSFER = transfer(new BigDecimal("25.0000"));

    private static Transfer transfer(BigDecimal amount) {
        return new Transfer(
                TRANSFER_ID,
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
                SENDER_ID,
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000004"),
                RECIPIENT_ID,
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000006"),
                amount,
                "EUR",
                "rent",
                AT);
    }

    static Stream<Arguments> events() {
        return Stream.of(
                Arguments.argumentSet(
                        "TransferInitiated",
                        new OutgoingTransferEvent.TransferInitiated(TRANSFER, AT),
                        new TransferInitiated(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR")),
                Arguments.argumentSet(
                        "FundsReserved",
                        new OutgoingTransferEvent.FundsReserved(TRANSFER, AT),
                        new FundsReserved(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR")),
                Arguments.argumentSet(
                        "TransferPosted",
                        new OutgoingTransferEvent.TransferPosted(TRANSFER, AT),
                        new TransferPosted(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR")),
                Arguments.argumentSet(
                        "TransferBlocked",
                        new OutgoingTransferEvent.TransferBlocked(TRANSFER, AT, DEADLINE),
                        new TransferBlocked(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR", DEADLINE)),
                Arguments.argumentSet(
                        "TransferFailed",
                        new OutgoingTransferEvent.TransferFailed(TRANSFER, AT, TransferFailureReason.SCREENING_TIMEOUT),
                        new TransferFailed(
                                TRANSFER_ID,
                                SENDER_ID,
                                RECIPIENT_ID,
                                "25.0000",
                                "EUR",
                                FailureReason.SCREENING_TIMEOUT)));
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("An event maps to the record of its schema")
    void anEventMapsToItsRecord(OutgoingTransferEvent event, SpecificRecord expected) {
        assertThat(TransferEventPayloadMapper.payloadFromOutgoingTransferEvent(event))
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("The amount keeps the scale the transfer holds, written without an exponent")
    void theAmountIsAPlainDecimalString() {
        Transfer large = transfer(new BigDecimal("1E+3"));

        assertThat(TransferEventPayloadMapper.payloadFromOutgoingTransferEvent(
                        new OutgoingTransferEvent.TransferPosted(large, AT)))
                .isEqualTo(new TransferPosted(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "1000", "EUR"));
    }

    @ParameterizedTest
    @EnumSource(TransferFailureReason.class)
    @DisplayName("Every failure reason has its symbol in the schema")
    void everyFailureReasonHasItsSymbol(TransferFailureReason reason) {
        SpecificRecord payload = TransferEventPayloadMapper.payloadFromOutgoingTransferEvent(
                new OutgoingTransferEvent.TransferFailed(TRANSFER, AT, reason));

        assertThat(((TransferFailed) payload).getReason().name()).isEqualTo(reason.name());
    }
}
