package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SagaServiceOverdueSweepTest {

    private final TransferInitiationPort transferInitiation = mock(TransferInitiationPort.class);
    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final TransferBacklogPort transferBacklog = mock(TransferBacklogPort.class);
    private final LedgerFundsPort ledgerFunds = mock(LedgerFundsPort.class);
    private final SagaTransitionWriter writer = mock(SagaTransitionWriter.class);
    private final SagaService service = new SagaService(
            transferInitiation,
            transferLookup,
            transferBacklog,
            mock(TransferSagaStepStorePort.class),
            mock(TransferEventPublishingPort.class),
            ledgerFunds,
            writer,
            mock(TransferMetricsPort.class),
            Clock.systemUTC(),
            new SagaSettings(5000, 10000, 120000, 5000, 100, 100),
            "code");

    private Transfer transfer() {
        return new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                null,
                Instant.now());
    }

    @Test
    void aTransferAnotherActorMovedOnSinceTheQueryIsNeitherCountedNorReleased() {
        Transfer overdue = new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                null,
                Instant.now());
        when(transferBacklog.listOverdueScreenings(any(), anyInt())).thenReturn(List.of(overdue));
        when(writer.tryApplyTimedOut(
                        overdue.getId(), overdue, TransferStatus.SCREENING, TransferFailureReason.SCREENING_TIMEOUT))
                .thenReturn(false);

        int ended = service.sweepOverdueTransfers();

        assertThat(ended).isZero();
        verify(ledgerFunds, never()).releaseReservation(any(), any());
    }

    @Test
    void aTransferThatCannotBeFailedDoesNotStopTheSweepOfTheOthers() {
        Transfer broken = transfer();
        Transfer healthy = transfer();
        when(transferBacklog.listOverdueScreenings(any(), anyInt())).thenReturn(List.of(broken, healthy));
        when(writer.tryApplyTimedOut(
                        broken.getId(), broken, TransferStatus.SCREENING, TransferFailureReason.SCREENING_TIMEOUT))
                .thenThrow(new IllegalStateException("outbox payload cannot be written"));
        when(writer.tryApplyTimedOut(
                        healthy.getId(), healthy, TransferStatus.SCREENING, TransferFailureReason.SCREENING_TIMEOUT))
                .thenReturn(true);

        int ended = service.sweepOverdueTransfers();

        assertThat(ended).isEqualTo(1);
        verify(ledgerFunds).releaseReservation(healthy.getId().toString(), healthy.getReservationId());
        verify(ledgerFunds, never()).releaseReservation(broken.getId().toString(), broken.getReservationId());
    }

    @Test
    void eachKindOfWaitIsQueriedWithTheBatchLimitOf100() {
        service.sweepOverdueTransfers();

        verify(transferBacklog).listOverdueScreenings(any(Instant.class), eq(100));
        verify(transferBacklog).listOverdueConfirmations(any(Instant.class), eq(100));
        verifyNoMoreInteractions(transferBacklog);
        verifyNoInteractions(transferInitiation, transferLookup);
    }

    @Test
    void anUnavailableLedgerLeavesTheBlockedTransferForTheNextSweep() {
        Transfer screening = transfer();
        Transfer blocked = transfer();
        when(transferBacklog.listOverdueScreenings(any(), anyInt()))
                .thenReturn(List.of(screening))
                .thenReturn(List.of());
        when(transferBacklog.listOverdueConfirmations(any(), anyInt())).thenReturn(List.of(blocked));
        when(writer.tryApplyTimedOut(
                        screening.getId(),
                        screening,
                        TransferStatus.SCREENING,
                        TransferFailureReason.SCREENING_TIMEOUT))
                .thenReturn(true);
        when(writer.tryApplyTimedOut(
                        blocked.getId(), blocked, TransferStatus.BLOCKED, TransferFailureReason.VERIFICATION_EXPIRED))
                .thenReturn(true);
        doThrow(new LedgerUnavailableException(new RuntimeException("down")))
                .doNothing()
                .when(ledgerFunds)
                .releaseReservation(screening.getId().toString(), screening.getReservationId());

        int firstSweep = service.sweepOverdueTransfers();

        assertThat(firstSweep).isEqualTo(1);
        verify(writer, never()).tryApplyTimedOut(any(), eq(blocked), any(), any());

        int secondSweep = service.sweepOverdueTransfers();

        assertThat(secondSweep).isEqualTo(1);
        verify(writer)
                .tryApplyTimedOut(
                        blocked.getId(), blocked, TransferStatus.BLOCKED, TransferFailureReason.VERIFICATION_EXPIRED);
        verify(ledgerFunds).releaseReservation(blocked.getId().toString(), blocked.getReservationId());
    }

    @Test
    void aReleaseThatFailsUnexpectedlyDoesNotStopTheSweepOfTheOthers() {
        Transfer broken = transfer();
        Transfer healthy = transfer();
        when(transferBacklog.listOverdueScreenings(any(), anyInt())).thenReturn(List.of(broken, healthy));
        when(writer.tryApplyTimedOut(
                        broken.getId(), broken, TransferStatus.SCREENING, TransferFailureReason.SCREENING_TIMEOUT))
                .thenReturn(true);
        when(writer.tryApplyTimedOut(
                        healthy.getId(), healthy, TransferStatus.SCREENING, TransferFailureReason.SCREENING_TIMEOUT))
                .thenReturn(true);
        doThrow(new IllegalStateException("unexpected"))
                .when(ledgerFunds)
                .releaseReservation(broken.getId().toString(), broken.getReservationId());

        int ended = service.sweepOverdueTransfers();

        assertThat(ended).isEqualTo(2);
        verify(ledgerFunds).releaseReservation(healthy.getId().toString(), healthy.getReservationId());
        verify(writer).recordReleased(healthy.getId());
        verify(writer, never()).recordReleased(broken.getId());
    }
}
