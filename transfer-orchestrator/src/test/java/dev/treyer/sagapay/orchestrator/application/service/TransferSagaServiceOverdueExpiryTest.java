package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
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

class TransferSagaServiceOverdueExpiryTest {

    private final TransferInitiationPort transferInitiation = mock(TransferInitiationPort.class);
    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final TransferBacklogPort transferBacklog = mock(TransferBacklogPort.class);
    private final LedgerFundsPort ledgerFunds = mock(LedgerFundsPort.class);
    private final TransferSagaTransitionWriter writer = mock(TransferSagaTransitionWriter.class);
    private final RecordingTransferTracing transferTracing = new RecordingTransferTracing();
    private final TransferSagaService service = new TransferSagaService(
            transferInitiation,
            transferLookup,
            transferBacklog,
            mock(TransferSagaStepStorePort.class),
            mock(OutgoingTransferEventPublishingPort.class),
            ledgerFunds,
            writer,
            mock(TransferMetricsPort.class),
            transferTracing,
            Clock.systemUTC(),
            new TransferSagaSettings(5000, 10000, 120000, 5000, 100, 100, 1, 30000, 500),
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
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt())).thenReturn(List.of(overdue));
        when(writer.tryApplyScreeningTimedOut(overdue.getId(), overdue)).thenReturn(false);

        int ended = service.expireOverdueTransfers();

        assertThat(ended).isZero();
        verify(ledgerFunds, never()).releaseReservation(any(), any());
    }

    @Test
    void aTransferThatCannotBeFailedDoesNotStopTheExpiryOfTheOthers() {
        Transfer broken = transfer();
        Transfer healthy = transfer();
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt())).thenReturn(List.of(broken, healthy));
        when(writer.tryApplyScreeningTimedOut(broken.getId(), broken))
                .thenThrow(new IllegalStateException("outbox payload cannot be written"));
        when(writer.tryApplyScreeningTimedOut(healthy.getId(), healthy)).thenReturn(true);

        int ended = service.expireOverdueTransfers();

        assertThat(ended).isEqualTo(1);
        verify(ledgerFunds).releaseReservation(healthy.getId().toString(), healthy.getReservationId());
        verify(ledgerFunds, never()).releaseReservation(broken.getId().toString(), broken.getReservationId());
        assertThat(transferTracing.events())
                .containsExactly(
                        "opened EXPIRY " + broken.getId(),
                        "failed " + broken.getId() + " by IllegalStateException",
                        "closed " + broken.getId(),
                        "opened EXPIRY " + healthy.getId(),
                        "closed " + healthy.getId());
    }

    @Test
    void eachKindOfWaitIsQueriedWithTheBatchLimitOf100() {
        service.expireOverdueTransfers();

        verify(transferBacklog).listTransfersWithOverdueScreening(any(Instant.class), eq(100));
        verify(transferBacklog).listTransfersWithOverdueConfirmation(any(Instant.class), eq(100));
        verifyNoMoreInteractions(transferBacklog);
        verifyNoInteractions(transferInitiation, transferLookup);
    }

    @Test
    void anUnavailableLedgerLeavesTheBlockedTransferForTheNextRun() {
        Transfer screening = transfer();
        Transfer blocked = transfer();
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt()))
                .thenReturn(List.of(screening))
                .thenReturn(List.of());
        when(transferBacklog.listTransfersWithOverdueConfirmation(any(), anyInt()))
                .thenReturn(List.of(blocked));
        when(writer.tryApplyScreeningTimedOut(screening.getId(), screening)).thenReturn(true);
        when(writer.tryApplyConfirmationExpired(blocked.getId(), blocked)).thenReturn(true);
        doThrow(new LedgerUnavailableException(new RuntimeException("down")))
                .doNothing()
                .when(ledgerFunds)
                .releaseReservation(screening.getId().toString(), screening.getReservationId());

        int firstRun = service.expireOverdueTransfers();

        assertThat(firstRun).isEqualTo(1);
        verify(writer, never()).tryApplyConfirmationExpired(any(), eq(blocked));
        assertThat(transferTracing.events())
                .containsExactly(
                        "opened EXPIRY " + screening.getId(),
                        "failed " + screening.getId() + " by LedgerUnavailableException",
                        "closed " + screening.getId());

        int secondRun = service.expireOverdueTransfers();

        assertThat(secondRun).isEqualTo(1);
        verify(writer).tryApplyConfirmationExpired(blocked.getId(), blocked);
        verify(ledgerFunds).releaseReservation(blocked.getId().toString(), blocked.getReservationId());
    }

    @Test
    void aReleaseThatFailsUnexpectedlyDoesNotStopTheExpiryOfTheOthers() {
        Transfer broken = transfer();
        Transfer healthy = transfer();
        when(transferBacklog.listTransfersWithOverdueScreening(any(), anyInt())).thenReturn(List.of(broken, healthy));
        when(writer.tryApplyScreeningTimedOut(broken.getId(), broken)).thenReturn(true);
        when(writer.tryApplyScreeningTimedOut(healthy.getId(), healthy)).thenReturn(true);
        doThrow(new IllegalStateException("unexpected"))
                .when(ledgerFunds)
                .releaseReservation(broken.getId().toString(), broken.getReservationId());

        int ended = service.expireOverdueTransfers();

        assertThat(ended).isEqualTo(2);
        verify(ledgerFunds).releaseReservation(healthy.getId().toString(), healthy.getReservationId());
        verify(writer).markReservationReleased(healthy.getId());
        verify(writer, never()).markReservationReleased(broken.getId());
    }
}
