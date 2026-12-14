package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.ScreeningResultClaimPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTransitionPort;
import dev.treyer.sagapay.orchestrator.application.service.TransferSagaTransitionWriter.FlagOutcome;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransferSagaTransitionWriterFlagTest {

    private static final Instant NOW = Instant.parse("2026-11-07T10:00:00Z");
    private static final long WINDOW_MS = 120_000;
    private static final long MARGIN_MS = 5_000;
    private static final BigDecimal SCORE = new BigDecimal("0.9000");
    private static final List<String> REASONS = List.of("NEW_RECIPIENT");

    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final TransferTransitionPort transferTransitions = mock(TransferTransitionPort.class);
    private final TransferSagaStepStorePort transferSagaStepStore = mock(TransferSagaStepStorePort.class);
    private final TransferEventPublishingPort transferEventPublishing = mock(TransferEventPublishingPort.class);
    private final ScreeningResultClaimPort screeningResultClaim = mock(ScreeningResultClaimPort.class);
    private final TransferSagaTransitionWriter writer = new TransferSagaTransitionWriter(
            transferLookup,
            transferTransitions,
            transferSagaStepStore,
            transferEventPublishing,
            screeningResultClaim,
            Clock.fixed(NOW, ZoneOffset.UTC),
            new TransferSagaSettings(5000, 10000, WINDOW_MS, MARGIN_MS, 100, 100));

    private final UUID transferId = UUID.randomUUID();
    private final ScreeningResult flagged =
            new ScreeningResult(UUID.randomUUID(), transferId, ScreeningDecision.FLAGGED, SCORE, REASONS);

    @BeforeEach
    void setUp() {
        when(screeningResultClaim.tryMarkProcessed(flagged.eventId(), "orchestrator-fraud"))
                .thenReturn(true);
        when(transferTransitions.tryApplyFlagged(transferId, SCORE, REASONS, NOW))
                .thenReturn(true);
        when(transferTransitions.tryExpireFlagged(transferId, SCORE, REASONS, NOW))
                .thenReturn(true);
    }

    private void screening(Instant reservationExpiresAt) {
        Transfer transfer = mock(Transfer.class);
        when(transfer.getId()).thenReturn(transferId);
        when(transfer.getSenderId()).thenReturn(UUID.randomUUID());
        when(transfer.getRecipientId()).thenReturn(UUID.randomUUID());
        when(transfer.getAmount()).thenReturn(BigDecimal.TEN);
        when(transfer.getCurrency()).thenReturn("EUR");
        when(transfer.getStatus()).thenReturn(TransferStatus.SCREENING);
        when(transfer.getReservationExpiresAt()).thenReturn(reservationExpiresAt);
        when(transferLookup.find(transferId)).thenReturn(Optional.of(transfer));
    }

    private TransferSagaStep.Confirm.Opened savedConfirmation() {
        return (TransferSagaStep.Confirm.Opened) savedSteps(1).get(0);
    }

    private List<TransferSagaStep> savedSteps(int count) {
        ArgumentCaptor<TransferSagaStep> saved = ArgumentCaptor.forClass(TransferSagaStep.class);
        verify(transferSagaStepStore, times(count)).save(saved.capture());
        return saved.getAllValues();
    }

    @Test
    void aBlockedTransferOpensItsConfirmationWaitUnderTheConfirmStep() {
        screening(NOW.plusMillis(WINDOW_MS + MARGIN_MS + 1));

        writer.applyFlagged(flagged);

        assertThat(savedSteps(1))
                .containsExactly(new TransferSagaStep.Confirm.Opened(
                        transferId, NOW, NOW.plusMillis(WINDOW_MS), SCORE, REASONS));
    }

    @Test
    void aReservationOutlastingTheWindowLeavesItWhole() {
        screening(NOW.plusMillis(WINDOW_MS + MARGIN_MS + 1));

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.BLOCKED);

        assertThat(savedConfirmation().deadline()).isEqualTo(NOW.plusMillis(WINDOW_MS));
    }

    @Test
    void aReservationEndingExactlyAfterTheMarginLeavesTheWindowWhole() {
        screening(NOW.plusMillis(WINDOW_MS + MARGIN_MS));

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.BLOCKED);

        assertThat(savedConfirmation().deadline()).isEqualTo(NOW.plusMillis(WINDOW_MS));
    }

    @Test
    @Tag("M3-S50")
    @DisplayName("A reservation expiring first shortens the confirmation window")
    void aReservationExpiringFirstShortensTheWindow() {
        Instant expiresAt = NOW.plusSeconds(60);
        screening(expiresAt);

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.BLOCKED_SHORTENED);

        assertThat(savedConfirmation().deadline()).isEqualTo(expiresAt.minusMillis(MARGIN_MS));
    }

    /** The writer at a clock reading {@code now}, which the stubs of {@link #setUp} do not cover. */
    private TransferSagaTransitionWriter writerAt(Instant now) {
        when(transferTransitions.tryApplyFlagged(transferId, SCORE, REASONS, now))
                .thenReturn(true);
        return new TransferSagaTransitionWriter(
                transferLookup,
                transferTransitions,
                transferSagaStepStore,
                transferEventPublishing,
                screeningResultClaim,
                Clock.fixed(now, ZoneOffset.UTC),
                new TransferSagaSettings(5000, 10000, WINDOW_MS, MARGIN_MS, 100, 100));
    }

    private Instant savedBlockedDeadline() {
        ArgumentCaptor<OutgoingTransferEvent.TransferBlocked> saved =
                ArgumentCaptor.forClass(OutgoingTransferEvent.TransferBlocked.class);
        verify(transferEventPublishing).enqueue(saved.capture());
        return saved.getValue().confirmationDeadline();
    }

    @Test
    @DisplayName("The window end is cut to microseconds, and the event carries the step's deadline")
    void theWindowEndIsCutToMicrosecondsAndTheEventCarriesIt() {
        screening(NOW.plusSeconds(600));
        Instant now = NOW.plusNanos(123_456_789);

        assertThat(writerAt(now).applyFlagged(flagged)).isEqualTo(FlagOutcome.BLOCKED);

        Instant expected = NOW.plusMillis(WINDOW_MS).plusNanos(123_456_000);
        assertThat(savedConfirmation().deadline()).isEqualTo(expected);
        assertThat(savedBlockedDeadline()).isEqualTo(expected);
    }

    @Test
    @DisplayName("The reservation limit is cut to microseconds, and the event carries the step's deadline")
    void theReservationLimitIsCutToMicrosecondsAndTheEventCarriesIt() {
        screening(NOW.plusSeconds(60).plusNanos(999));

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.BLOCKED_SHORTENED);

        Instant expected = NOW.plusSeconds(55);
        assertThat(savedConfirmation().deadline()).isEqualTo(expected);
        assertThat(savedBlockedDeadline()).isEqualTo(expected);
    }

    @Test
    @DisplayName("A window and a reservation limit that differ only below a microsecond leave the window whole")
    void aLimitDifferingFromTheWindowBelowAMicrosecondLeavesTheWindowWhole() {
        Instant now = NOW.plusNanos(1_900);
        Instant windowEnd = now.plusMillis(WINDOW_MS);
        // Before the cut the limit (1 100 ns past the second) is earlier than the window end (1 900 ns).
        screening(NOW.plusMillis(WINDOW_MS + MARGIN_MS).plusNanos(1_100));

        assertThat(writerAt(now).applyFlagged(flagged)).isEqualTo(FlagOutcome.BLOCKED);

        assertThat(windowEnd).isEqualTo(NOW.plusMillis(WINDOW_MS).plusNanos(1_900));
        assertThat(savedConfirmation().deadline())
                .isEqualTo(NOW.plusMillis(WINDOW_MS).plusNanos(1_000));
    }

    @Test
    @Tag("M3-S51")
    @DisplayName("A reservation leaving no time to confirm fails the transfer and releases it")
    void aReservationLeavingNoTimeFailsTheTransfer() {
        screening(NOW.plusMillis(MARGIN_MS));

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.EXPIRED);

        verify(transferTransitions, never()).tryApplyFlagged(any(), any(), any(), any());
        verify(transferTransitions).markReleasePending(transferId);
        verify(transferEventPublishing)
                .enqueue(new OutgoingTransferEvent.TransferFailed(
                        transferLookup.find(transferId).orElseThrow(),
                        NOW,
                        TransferFailureReason.VERIFICATION_EXPIRED));
        assertThat(savedSteps(2))
                .containsExactly(
                        new TransferSagaStep.Screen.FlaggedTooLate(transferId, NOW, SCORE, REASONS),
                        new TransferSagaStep.Release.Pending(transferId, NOW));
    }

    @Test
    void aFlagForATransferNoLongerInScreeningIsRecordedAndChangesNothing() {
        Transfer failed = mock(Transfer.class);
        when(failed.getStatus()).thenReturn(TransferStatus.FAILED);
        when(transferLookup.find(transferId)).thenReturn(Optional.of(failed));

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.SKIPPED);

        verify(transferTransitions, never()).tryApplyFlagged(any(), any(), any(), any());
        verify(transferSagaStepStore, never()).save(any());
    }

    @Test
    void aFlagForAnUnknownTransferIsRecordedAndChangesNothing() {
        when(transferLookup.find(transferId)).thenReturn(Optional.empty());

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.SKIPPED);

        verify(transferSagaStepStore, never()).save(any());
    }

    @Test
    void aFlagArrivingPastTheScreeningDeadlineChangesNothing() {
        screening(NOW.plusSeconds(300));
        when(transferTransitions.tryApplyFlagged(transferId, SCORE, REASONS, NOW))
                .thenReturn(false);

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.SKIPPED);

        verify(transferSagaStepStore, never()).save(any());
    }

    @Test
    void aFlagWithNoTimeLeftArrivingPastTheScreeningDeadlineChangesNothing() {
        screening(NOW);
        when(transferTransitions.tryExpireFlagged(transferId, SCORE, REASONS, NOW))
                .thenReturn(false);

        assertThat(writer.applyFlagged(flagged)).isEqualTo(FlagOutcome.SKIPPED);

        verify(transferSagaStepStore, never()).save(any());
        verify(transferEventPublishing, never()).enqueue(any());
    }
}
