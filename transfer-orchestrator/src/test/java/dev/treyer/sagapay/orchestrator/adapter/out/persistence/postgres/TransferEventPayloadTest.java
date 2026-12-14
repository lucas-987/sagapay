package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferEventPayload.FundsReservedPayload;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferEventPayload.TransferBlockedPayload;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferEventPayload.TransferFailedPayload;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferEventPayload.TransferInitiatedPayload;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferEventPayload.TransferPostedPayload;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TransferEventPayloadTest {

    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final UUID SENDER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");
    private static final UUID RECIPIENT_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005");
    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Transfer TRANSFER = new Transfer(
            TRANSFER_ID,
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
            SENDER_ID,
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000004"),
            RECIPIENT_ID,
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000006"),
            new BigDecimal("25.0000"),
            "EUR",
            "rent",
            AT);

    static Stream<Arguments> eventsWithNoFieldOfTheirOwn() {
        return Stream.of(
                Arguments.argumentSet(
                        "TransferInitiated",
                        new OutgoingTransferEvent.TransferInitiated(TRANSFER, AT),
                        new TransferInitiatedPayload(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR"),
                        "TransferInitiated"),
                Arguments.argumentSet(
                        "FundsReserved",
                        new OutgoingTransferEvent.FundsReserved(TRANSFER, AT),
                        new FundsReservedPayload(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR"),
                        "FundsReserved"),
                Arguments.argumentSet(
                        "TransferPosted",
                        new OutgoingTransferEvent.TransferPosted(TRANSFER, AT),
                        new TransferPostedPayload(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR"),
                        "TransferPosted"));
    }

    @ParameterizedTest
    @MethodSource("eventsWithNoFieldOfTheirOwn")
    @DisplayName("An event with no field of its own maps to its own payload, which names it")
    void anEventMapsToItsOwnPayload(OutgoingTransferEvent event, TransferEventPayload expected, String eventType) {
        TransferEventPayload payload = TransferEventPayload.fromOutgoingTransferEvent(event);

        assertThat(payload).isEqualTo(expected);
        assertThat(payload.eventType()).isEqualTo(eventType);
    }

    @Test
    @DisplayName("A blocked transfer maps to the common fields and its confirmation deadline")
    void aBlockedTransferCarriesItsDeadline() {
        Instant deadline = Instant.parse("2026-12-01T10:02:00.123456Z");

        assertThat(TransferEventPayload.fromOutgoingTransferEvent(
                        new OutgoingTransferEvent.TransferBlocked(TRANSFER, AT, deadline)))
                .isEqualTo(new TransferBlockedPayload(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR", deadline))
                .extracting(TransferEventPayload::eventType)
                .isEqualTo("TransferBlocked");
    }

    @Test
    @DisplayName("A failed transfer maps to the common fields and the code of its reason")
    void aFailedTransferCarriesItsReason() {
        assertThat(TransferEventPayload.fromOutgoingTransferEvent(new OutgoingTransferEvent.TransferFailed(
                        TRANSFER, AT, TransferFailureReason.SCREENING_TIMEOUT)))
                .isEqualTo(new TransferFailedPayload(
                        TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "25.0000", "EUR", "SCREENING_TIMEOUT"))
                .extracting(TransferEventPayload::eventType)
                .isEqualTo("TransferFailed");
    }

    @Test
    @DisplayName("The amount keeps the scale the transfer holds, written without an exponent")
    void theAmountIsAPlainDecimalString() {
        Transfer large = new Transfer(
                TRANSFER_ID,
                UUID.randomUUID(),
                SENDER_ID,
                UUID.randomUUID(),
                RECIPIENT_ID,
                UUID.randomUUID(),
                new BigDecimal("1E+3"),
                "EUR",
                null,
                AT);

        assertThat(TransferEventPayload.fromOutgoingTransferEvent(new OutgoingTransferEvent.TransferPosted(large, AT)))
                .isEqualTo(new TransferPostedPayload(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "1000", "EUR"));
    }
}
