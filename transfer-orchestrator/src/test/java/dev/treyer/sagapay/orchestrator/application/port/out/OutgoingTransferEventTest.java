package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent.FundsReserved;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent.TransferBlocked;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent.TransferFailed;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent.TransferInitiated;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent.TransferPosted;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutgoingTransferEventTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Transfer TRANSFER = new Transfer(
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000004"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000006"),
            new BigDecimal("25.0000"),
            "EUR",
            null,
            AT);

    static Stream<Arguments> missingFields() {
        return Stream.of(
                Arguments.argumentSet(
                        "TransferInitiated without its transfer",
                        (ThrowingCallable) () -> new TransferInitiated(null, AT),
                        "transfer"),
                Arguments.argumentSet(
                        "TransferInitiated without its instant",
                        (ThrowingCallable) () -> new TransferInitiated(TRANSFER, null),
                        "occurredAt"),
                Arguments.argumentSet(
                        "FundsReserved without its transfer",
                        (ThrowingCallable) () -> new FundsReserved(null, AT),
                        "transfer"),
                Arguments.argumentSet(
                        "FundsReserved without its instant",
                        (ThrowingCallable) () -> new FundsReserved(TRANSFER, null),
                        "occurredAt"),
                Arguments.argumentSet(
                        "TransferPosted without its transfer",
                        (ThrowingCallable) () -> new TransferPosted(null, AT),
                        "transfer"),
                Arguments.argumentSet(
                        "TransferPosted without its instant",
                        (ThrowingCallable) () -> new TransferPosted(TRANSFER, null),
                        "occurredAt"),
                Arguments.argumentSet(
                        "TransferBlocked without its transfer",
                        (ThrowingCallable) () -> new TransferBlocked(null, AT, AT.plusSeconds(120)),
                        "transfer"),
                Arguments.argumentSet(
                        "TransferBlocked without its confirmation deadline",
                        (ThrowingCallable) () -> new TransferBlocked(TRANSFER, AT, null),
                        "confirmationDeadline"),
                Arguments.argumentSet(
                        "TransferBlocked without its instant",
                        (ThrowingCallable) () -> new TransferBlocked(TRANSFER, null, AT.plusSeconds(120)),
                        "occurredAt"),
                Arguments.argumentSet(
                        "TransferFailed without its transfer",
                        (ThrowingCallable) () -> new TransferFailed(null, AT, TransferFailureReason.INSUFFICIENT_FUNDS),
                        "transfer"),
                Arguments.argumentSet(
                        "TransferFailed without its reason",
                        (ThrowingCallable) () -> new TransferFailed(TRANSFER, AT, null),
                        "reason"),
                Arguments.argumentSet(
                        "TransferFailed without its instant",
                        (ThrowingCallable)
                                () -> new TransferFailed(TRANSFER, null, TransferFailureReason.INSUFFICIENT_FUNDS),
                        "occurredAt"));
    }

    @ParameterizedTest
    @MethodSource("missingFields")
    @DisplayName("An event cannot be built without a field its contract requires")
    void anEventRefusesAMissingField(ThrowingCallable build, String field) {
        assertThatThrownBy(build)
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage(field);
    }
}
