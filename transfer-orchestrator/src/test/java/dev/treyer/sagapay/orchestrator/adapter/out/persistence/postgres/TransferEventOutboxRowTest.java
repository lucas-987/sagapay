package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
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
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TransferEventOutboxRowTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.5Z");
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
    private static final byte[] PAYLOAD = {0, 1, 2};

    static Stream<Arguments> events() {
        return Stream.of(
                Arguments.argumentSet("TransferInitiated", new OutgoingTransferEvent.TransferInitiated(TRANSFER, AT)),
                Arguments.argumentSet(
                        "TransferFailed",
                        new OutgoingTransferEvent.TransferFailed(
                                TRANSFER, AT, TransferFailureReason.VERIFICATION_EXPIRED)));
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("An event is written as one outbox row of the transfer, keyed by its sender, with its type and bytes")
    void anEventIsWrittenAsOneRow(OutgoingTransferEvent event) {
        TransferEventOutboxRow row =
                TransferEventOutboxRow.fromOutgoingTransferEvent(event, "Some.v1", PAYLOAD, Optional.empty());

        assertThat(row.getId()).isNotNull();
        assertThat(row)
                .extracting(
                        TransferEventOutboxRow::getAggregateType,
                        TransferEventOutboxRow::getAggregateId,
                        TransferEventOutboxRow::getPartitionKey,
                        TransferEventOutboxRow::getEventType,
                        TransferEventOutboxRow::getPayload,
                        TransferEventOutboxRow::getCreatedAt)
                .containsExactly(
                        "Transfer",
                        UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001"),
                        "0a1b2c3d-0000-4000-8000-000000000003",
                        "Some.v1",
                        PAYLOAD,
                        AT);
    }

    @Test
    @DisplayName("Each row gets an id of its own, the CloudEvent id of its publication")
    void eachRowGetsAnIdOfItsOwn() {
        OutgoingTransferEvent event = new OutgoingTransferEvent.TransferInitiated(TRANSFER, AT);

        TransferEventOutboxRow first =
                TransferEventOutboxRow.fromOutgoingTransferEvent(event, "Some.v1", PAYLOAD, Optional.empty());
        TransferEventOutboxRow second =
                TransferEventOutboxRow.fromOutgoingTransferEvent(event, "Some.v1", PAYLOAD, Optional.empty());

        assertThat(first.getId()).isNotNull().isNotEqualTo(second.getId());
    }

    @Test
    @DisplayName("The traceparent current when the event is written is stored in its row")
    void theCurrentTraceparentIsStoredInTheRow() {
        Traceparent current = Traceparent.newInstance("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7", true);

        TransferEventOutboxRow row = TransferEventOutboxRow.fromOutgoingTransferEvent(
                new OutgoingTransferEvent.FundsReserved(TRANSFER, AT), "Some.v1", PAYLOAD, Optional.of(current));

        assertThat(row.getTraceparent()).isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    @Test
    @DisplayName("An event written outside any trace stores no traceparent")
    void anEventWrittenOutsideAnyTraceStoresNoTraceparent() {
        TransferEventOutboxRow row = TransferEventOutboxRow.fromOutgoingTransferEvent(
                new OutgoingTransferEvent.FundsReserved(TRANSFER, AT), "Some.v1", PAYLOAD, Optional.empty());

        assertThat(row.getTraceparent()).isNull();
    }
}
