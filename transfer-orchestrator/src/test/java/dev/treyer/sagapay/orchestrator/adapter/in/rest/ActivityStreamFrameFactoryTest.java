package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.activity.model.TransferBlockedData;
import dev.treyer.sagapay.activity.model.TransferFailedData;
import dev.treyer.sagapay.activity.model.TransferPostedData;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityStreamFrameFactoryTest {

    private static final UUID EVENT_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000e1");
    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final UUID SENDER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");
    private static final UUID RECIPIENT_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00.123400Z");
    private static final String TEXT = "text/plain;charset=UTF-8";
    private static final String JSON = MediaType.APPLICATION_JSON.toString();

    private static TransferEvent event(TransferEvent.Outcome outcome, TransferFailureReason reason, Instant deadline) {
        return new TransferEvent(
                EVENT_ID,
                outcome,
                TRANSFER_ID,
                SENDER_ID,
                RECIPIENT_ID,
                new BigDecimal("80.0000"),
                "EUR",
                reason,
                deadline);
    }

    /** Each part of the SSE event with its media type: the header lines, the data, the blank line. */
    private static List<List<Object>> partsOf(SseEmitter.SseEventBuilder sseEvent) {
        return sseEvent.build().stream()
                .map(part -> List.of(part.getData(), String.valueOf(part.getMediaType())))
                .toList();
    }

    private static List<List<Object>> expectedParts(String name, Object data) {
        return List.of(
                List.of("id:" + EVENT_ID + "\nevent:" + name + "\ndata:", TEXT),
                List.of(data, JSON),
                List.of("\n\n", TEXT));
    }

    @Test
    @DisplayName("A posted transfer is sent as transfer.posted with the transfer's fields")
    void aPostedTransferIsSentAsItsFrame() {
        assertThat(partsOf(ActivityStreamFrameFactory.sseEventFromTransferEvent(
                        event(TransferEvent.Outcome.POSTED, null, null))))
                .isEqualTo(expectedParts(
                        "transfer.posted",
                        new TransferPostedData(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "80.0000", "EUR")));
    }

    @Test
    @DisplayName("A blocked transfer seen by its sender carries the confirmation deadline")
    void aBlockedTransferCarriesItsDeadline() {
        assertThat(partsOf(ActivityStreamFrameFactory.sseEventFromTransferEvent(
                        event(TransferEvent.Outcome.BLOCKED, null, DEADLINE))))
                .isEqualTo(expectedParts(
                        "transfer.blocked",
                        new TransferBlockedData(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "80.0000", "EUR")
                                .confirmationDeadline(DEADLINE)));
    }

    @Test
    @DisplayName("A blocked transfer seen by its recipient has no deadline")
    void aBlockedTransferWithoutDeadline() {
        assertThat(partsOf(ActivityStreamFrameFactory.sseEventFromTransferEvent(
                        event(TransferEvent.Outcome.BLOCKED, null, null))))
                .isEqualTo(expectedParts(
                        "transfer.blocked",
                        new TransferBlockedData(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "80.0000", "EUR")));
    }

    @Test
    @DisplayName("A failed transfer seen by its sender carries the cause")
    void aFailedTransferCarriesItsCause() {
        assertThat(partsOf(ActivityStreamFrameFactory.sseEventFromTransferEvent(
                        event(TransferEvent.Outcome.FAILED, TransferFailureReason.INSUFFICIENT_FUNDS, null))))
                .isEqualTo(expectedParts(
                        "transfer.failed",
                        new TransferFailedData(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "80.0000", "EUR")
                                .cause("INSUFFICIENT_FUNDS")));
    }

    @Test
    @DisplayName("A failed transfer seen by its recipient has no cause")
    void aFailedTransferWithoutCause() {
        assertThat(partsOf(ActivityStreamFrameFactory.sseEventFromTransferEvent(
                        event(TransferEvent.Outcome.FAILED, null, null))))
                .isEqualTo(expectedParts(
                        "transfer.failed",
                        new TransferFailedData(TRANSFER_ID, SENDER_ID, RECIPIENT_ID, "80.0000", "EUR")));
    }
}
