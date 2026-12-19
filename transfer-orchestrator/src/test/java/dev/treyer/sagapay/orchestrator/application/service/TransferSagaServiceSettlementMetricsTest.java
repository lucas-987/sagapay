package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferResumptionTracingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.application.service.TransferSagaTransitionWriter.FlagOutcome;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A transfer is settled once, by the call that moved it to its final state: a call that finds it
 * already moved on counts nothing. */
class TransferSagaServiceSettlementMetricsTest {

    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final TransferBacklogPort transferBacklog = mock(TransferBacklogPort.class);
    private final LedgerFundsPort ledgerFunds = mock(LedgerFundsPort.class);
    private final TransferSagaTransitionWriter writer = mock(TransferSagaTransitionWriter.class);
    private final TransferMetricsPort transferMetrics = mock(TransferMetricsPort.class);
    private final TransferSagaService service = new TransferSagaService(
            mock(TransferInitiationPort.class),
            transferLookup,
            transferBacklog,
            mock(TransferSagaStepStorePort.class),
            mock(OutgoingTransferEventPublishingPort.class),
            ledgerFunds,
            writer,
            transferMetrics,
            mock(TransferResumptionTracingPort.class),
            Clock.systemUTC(),
            new TransferSagaSettings(5000, 10000, 120000, 5000, 100, 100),
            "code");

    private Transfer transferIn(TransferStatus status) {
        Transfer transfer = mock(Transfer.class);
        UUID id = UUID.randomUUID();
        when(transfer.getId()).thenReturn(id);
        when(transfer.getStatus()).thenReturn(status);
        when(transfer.getSenderAccountId()).thenReturn(UUID.randomUUID());
        when(transfer.getRecipientAccountId()).thenReturn(UUID.randomUUID());
        when(transfer.getAmount()).thenReturn(BigDecimal.TEN);
        when(transfer.getCurrency()).thenReturn("EUR");
        when(transferLookup.find(id)).thenReturn(Optional.of(transfer));
        return transfer;
    }

    private static LedgerRejectedException refusal() {
        return new LedgerRejectedException(new TransferSagaStep.Rejection("NOT_FOUND", "refused"), null);
    }

    @Test
    void aTransferPostedByThisCallIsCountedPosted() {
        Transfer transfer = transferIn(TransferStatus.CLEARED);
        when(writer.tryApplyPosted(transfer.getId(), transfer)).thenReturn(true);

        service.postClearedTransfer(transfer.getId());

        verify(transferMetrics).markTransferPosted();
    }

    @Test
    void aTransferAnotherCallAlreadyPostedIsNotCounted() {
        Transfer transfer = transferIn(TransferStatus.CLEARED);
        when(writer.tryApplyPosted(transfer.getId(), transfer)).thenReturn(false);

        service.postClearedTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void aTransferNoLongerClearedIsNotCounted() {
        Transfer transfer = transferIn(TransferStatus.POSTED);

        service.postClearedTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void aPostingRefusedByTheLedgerIsCountedFailed() {
        Transfer transfer = transferIn(TransferStatus.CLEARED);
        doThrow(refusal()).when(ledgerFunds).postTransfer(any(), any(), any(), any(Money.class));
        when(writer.tryApplyPostingRejected(eq(transfer.getId()), eq(transfer), any()))
                .thenReturn(true);

        service.postClearedTransfer(transfer.getId());

        verify(transferMetrics).markTransferFailed();
    }

    @Test
    void aPostingRefusalAnotherCallAlreadyHandledIsNotCounted() {
        Transfer transfer = transferIn(TransferStatus.CLEARED);
        doThrow(refusal()).when(ledgerFunds).postTransfer(any(), any(), any(), any(Money.class));
        when(writer.tryApplyPostingRejected(eq(transfer.getId()), eq(transfer), any()))
                .thenReturn(false);

        service.postClearedTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void aReservationRefusedByTheLedgerIsCountedFailed() {
        Transfer transfer = transferIn(TransferStatus.INITIATED);
        doThrow(refusal()).when(ledgerFunds).reserveFunds(any(), any(), any(), any(Money.class));
        when(writer.tryApplyReservationRejected(eq(transfer.getId()), eq(transfer), any()))
                .thenReturn(true);

        service.advanceTransfer(transfer.getId());

        verify(transferMetrics).markTransferFailed();
    }

    @Test
    void aReservationRefusalAnotherCallAlreadyHandledIsNotCounted() {
        Transfer transfer = transferIn(TransferStatus.INITIATED);
        doThrow(refusal()).when(ledgerFunds).reserveFunds(any(), any(), any(), any(Money.class));
        when(writer.tryApplyReservationRejected(eq(transfer.getId()), eq(transfer), any()))
                .thenReturn(false);

        service.advanceTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void insufficientFundsAreCountedFailed() {
        Transfer transfer = transferIn(TransferStatus.INITIATED);
        when(ledgerFunds.reserveFunds(any(), any(), any(), any(Money.class)))
                .thenReturn(new TransferReservationResult.InsufficientFunds());
        when(writer.tryApplyInsufficientFunds(transfer.getId(), transfer)).thenReturn(true);

        service.advanceTransfer(transfer.getId());

        verify(transferMetrics).markTransferFailed();
    }

    @Test
    void insufficientFundsAnotherCallAlreadyHandledAreNotCounted() {
        Transfer transfer = transferIn(TransferStatus.INITIATED);
        when(ledgerFunds.reserveFunds(any(), any(), any(), any(Money.class)))
                .thenReturn(new TransferReservationResult.InsufficientFunds());
        when(writer.tryApplyInsufficientFunds(transfer.getId(), transfer)).thenReturn(false);

        service.advanceTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void aReservedTransferStillInScreeningIsNotCounted() {
        Transfer transfer = transferIn(TransferStatus.INITIATED);
        when(ledgerFunds.reserveFunds(any(), any(), any(), any(Money.class)))
                .thenReturn(new TransferReservationResult.Ok(UUID.randomUUID(), Instant.now()));
        when(writer.tryApplyFundsReserved(eq(transfer.getId()), eq(transfer), any(), any()))
                .thenReturn(true);

        service.advanceTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }

    private ScreeningResult flagged(UUID transferId) {
        return new ScreeningResult(
                UUID.randomUUID(),
                transferId,
                ScreeningDecision.FLAGGED,
                new BigDecimal("0.9000"),
                List.of("NEW_RECIPIENT"));
    }

    @Test
    void aFlaggedTransferThatFailsAtOnceIsCountedFailed() {
        Transfer transfer = transferIn(TransferStatus.FAILED);
        ScreeningResult result = flagged(transfer.getId());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.EXPIRED);

        service.applyScreeningResult(result);

        verify(transferMetrics).markTransferFailed();
    }

    @Test
    void aFlaggedTransferThatWaitsForItsSenderIsNotCounted() {
        ScreeningResult result = flagged(UUID.randomUUID());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.BLOCKED);

        service.applyScreeningResult(result);

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void aFlaggedResultThatChangesNothingIsNotCounted() {
        ScreeningResult result = flagged(UUID.randomUUID());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.SKIPPED);

        service.applyScreeningResult(result);

        verifyNoInteractions(transferMetrics);
    }

    @Test
    void aScreeningTimeoutIsCountedFailed() {
        Transfer overdue = transferIn(TransferStatus.SCREENING);
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt())).thenReturn(List.of(overdue));
        when(writer.tryApplyScreeningTimedOut(overdue.getId(), overdue)).thenReturn(true);

        service.expireOverdueTransfers();

        verify(transferMetrics).markTransferFailed();
    }

    @Test
    void anExpiredConfirmationIsCountedFailed() {
        Transfer overdue = transferIn(TransferStatus.BLOCKED);
        when(transferBacklog.listTransfersWithOverdueConfirmation(any(), anyInt()))
                .thenReturn(List.of(overdue));
        when(writer.tryApplyConfirmationExpired(overdue.getId(), overdue)).thenReturn(true);

        service.expireOverdueTransfers();

        verify(transferMetrics).markTransferFailed();
    }

    @Test
    void anOverdueTransferAnotherCallAlreadyEndedIsNotCounted() {
        Transfer overdue = transferIn(TransferStatus.SCREENING);
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt())).thenReturn(List.of(overdue));
        when(writer.tryApplyScreeningTimedOut(overdue.getId(), overdue)).thenReturn(false);

        service.expireOverdueTransfers();

        verifyNoInteractions(transferMetrics);
    }

    private static LedgerUnavailableException ledgerDown() {
        return new LedgerUnavailableException(new RuntimeException("connection refused"));
    }

    @Test
    void aFlaggedTransferWhoseConfirmationWindowIsShortenedWaitsForItsSenderAndIsNotSettled() {
        ScreeningResult result = flagged(UUID.randomUUID());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.BLOCKED_SHORTENED);

        service.applyScreeningResult(result);

        verify(transferMetrics).markConfirmationWindowShortened();
        verify(transferMetrics, never()).markTransferFailed();
        verify(transferMetrics, never()).markTransferPosted();
    }

    @Test
    void aFlaggedTransferThatFailsAtOnceIsCountedOnceWhenTheLedgerIsUnavailableOnTheRelease() {
        Transfer transfer = transferIn(TransferStatus.FAILED);
        ScreeningResult result = flagged(transfer.getId());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.EXPIRED);
        doThrow(ledgerDown()).when(ledgerFunds).releaseReservation(any(), any());

        service.applyScreeningResult(result);

        verify(transferMetrics, times(1)).markTransferFailed();
    }

    @Test
    void anOverdueTransferIsCountedOnceWhenTheLedgerIsUnavailableOnTheRelease() {
        Transfer overdue = transferIn(TransferStatus.SCREENING);
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt())).thenReturn(List.of(overdue));
        when(writer.tryApplyScreeningTimedOut(overdue.getId(), overdue)).thenReturn(true);
        doThrow(ledgerDown()).when(ledgerFunds).releaseReservation(any(), any());

        service.expireOverdueTransfers();

        verify(transferMetrics, times(1)).markTransferFailed();
    }

    @Test
    void aTransferStaysUncountedWhenTheLedgerIsUnavailableOnThePost() {
        Transfer transfer = transferIn(TransferStatus.CLEARED);
        doThrow(ledgerDown()).when(ledgerFunds).postTransfer(any(), any(), any(), any(Money.class));

        service.postClearedTransfer(transfer.getId());

        verifyNoInteractions(transferMetrics);
    }
}
