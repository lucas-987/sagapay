package dev.treyer.sagapay.orchestrator.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferNotFoundException;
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
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransferSagaServiceExpiryAndFlagTest {

    private static final int RESUMPTION_BATCH_SIZE = 7;

    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final TransferBacklogPort transferBacklog = mock(TransferBacklogPort.class);
    private final LedgerFundsPort ledgerFunds = mock(LedgerFundsPort.class);
    private final TransferSagaTransitionWriter writer = mock(TransferSagaTransitionWriter.class);
    private final TransferMetricsPort transferMetrics = mock(TransferMetricsPort.class);
    private final RecordingResumptionTracing resumptionTracing = new RecordingResumptionTracing();
    private final TransferSagaService service = new TransferSagaService(
            mock(TransferInitiationPort.class),
            transferLookup,
            transferBacklog,
            mock(TransferSagaStepStorePort.class),
            mock(OutgoingTransferEventPublishingPort.class),
            ledgerFunds,
            writer,
            transferMetrics,
            resumptionTracing,
            Clock.systemUTC(),
            new TransferSagaSettings(5000, 10000, 120000, 5000, 100, RESUMPTION_BATCH_SIZE),
            "code");

    // Attached to the service's logger: without a Spring context the JSON format is not
    // configured, and which test starts one first is not something a unit test may rely on.
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    /** What the service did with the trace of each transfer it retried, in order. */
    private static final class RecordingResumptionTracing implements TransferResumptionTracingPort {

        private final List<String> events = new ArrayList<>();

        @Override
        public void resumeInOwnTrace(UUID transferId, Runnable resumption) {
            events.add("opened " + transferId);
            try {
                resumption.run();
            } catch (RuntimeException e) {
                events.add("failed " + transferId + " by " + e.getClass().getSimpleName());
                throw e;
            } finally {
                events.add("closed " + transferId);
            }
        }
    }

    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(TransferSagaService.class);

    @BeforeEach
    void captureTheServiceLogs() {
        logs.start();
        serviceLogger.addAppender(logs);
    }

    @AfterEach
    void releaseTheServiceLogs() {
        serviceLogger.detachAppender(logs);
    }

    private static List<String> fieldsOf(ILoggingEvent event) {
        return Arrays.stream(event.getArgumentArray()).map(Object::toString).toList();
    }

    private Transfer cleared(UUID id) {
        Transfer transfer = mock(Transfer.class);
        when(transfer.getId()).thenReturn(id);
        when(transfer.getStatus()).thenReturn(TransferStatus.CLEARED);
        when(transfer.getSenderAccountId()).thenReturn(UUID.randomUUID());
        when(transfer.getRecipientAccountId()).thenReturn(UUID.randomUUID());
        when(transfer.getAmount()).thenReturn(BigDecimal.TEN);
        when(transfer.getCurrency()).thenReturn("EUR");
        when(transferLookup.find(id)).thenReturn(Optional.of(transfer));
        return transfer;
    }

    private void stuckCleared(Transfer... stuck) {
        when(transferBacklog.listStuckClearedTransfers(any(), anyInt())).thenReturn(List.of(stuck));
    }

    @Test
    void oneStuckTransferFailingDoesNotStopTheNextOnes() {
        UUID broken = UUID.randomUUID();
        UUID healthy = UUID.randomUUID();
        Transfer brokenTransfer = cleared(broken);
        Transfer healthyTransfer = cleared(healthy);
        stuckCleared(brokenTransfer, healthyTransfer);
        when(transferLookup.find(broken)).thenThrow(new IllegalStateException("corrupt row"));

        assertThat(service.resumeStuckTransfers()).isEqualTo(1);

        verify(writer).tryApplyPosted(eq(healthy), any());
        assertThat(resumptionTracing.events)
                .containsExactly(
                        "opened " + broken,
                        "failed " + broken + " by IllegalStateException",
                        "closed " + broken,
                        "opened " + healthy,
                        "closed " + healthy);
    }

    @Test
    void anUnavailableLedgerStopsTheExpiryAndKeepsTheCount() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Transfer firstTransfer = cleared(first);
        Transfer secondTransfer = cleared(second);
        stuckCleared(firstTransfer, secondTransfer);
        doThrow(new LedgerUnavailableException(new RuntimeException("down")))
                .when(ledgerFunds)
                .postTransfer(eq(second.toString()), any(), any(), any(Money.class));

        assertThat(service.resumeStuckTransfers()).isEqualTo(1);

        verify(transferBacklog, never()).listFailedTransfersWithPendingRelease(any(), anyInt());
        assertThat(resumptionTracing.events)
                .containsExactly(
                        "opened " + first,
                        "closed " + first,
                        "opened " + second,
                        "failed " + second + " by LedgerUnavailableException",
                        "closed " + second);
    }

    @Test
    void everyKindOfStuckWorkIsReadWithTheConfiguredBatchSize() {
        service.resumeStuckTransfers();

        verify(transferBacklog).listStuckInitiatedTransfers(any(), eq(RESUMPTION_BATCH_SIZE));
        verify(transferBacklog).listStuckClearedTransfers(any(), eq(RESUMPTION_BATCH_SIZE));
        verify(transferBacklog).listFailedTransfersWithPendingRelease(any(), eq(RESUMPTION_BATCH_SIZE));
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
    void aShortenedWindowIsCounted() {
        ScreeningResult result = flagged(UUID.randomUUID());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.BLOCKED_SHORTENED);

        service.applyScreeningResult(result);

        verify(transferMetrics).markConfirmationWindowShortened();
    }

    @Test
    void aWholeWindowIsNotCounted() {
        ScreeningResult result = flagged(UUID.randomUUID());
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.BLOCKED);

        service.applyScreeningResult(result);

        verify(transferMetrics, never()).markConfirmationWindowShortened();
    }

    @Test
    void aFlaggedTransferWithNoTimeLeftIsReleasedAtOnce() {
        UUID id = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();
        Transfer transfer = mock(Transfer.class);
        when(transfer.getId()).thenReturn(id);
        when(transfer.getReservationId()).thenReturn(reservationId);
        when(transferLookup.find(id)).thenReturn(Optional.of(transfer));
        ScreeningResult result = flagged(id);
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.EXPIRED);

        service.applyScreeningResult(result);

        verify(ledgerFunds).releaseReservation(id.toString(), reservationId);
        verify(writer).markReservationReleased(id);
    }

    @Test
    void anUnavailableLedgerLeavesTheReleaseToTheResumptionJob() {
        UUID id = UUID.randomUUID();
        Transfer transfer = mock(Transfer.class);
        when(transfer.getId()).thenReturn(id);
        when(transferLookup.find(id)).thenReturn(Optional.of(transfer));
        ScreeningResult result = flagged(id);
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.EXPIRED);
        doThrow(new LedgerUnavailableException(new RuntimeException("down")))
                .when(ledgerFunds)
                .releaseReservation(any(), any());

        assertThatCode(() -> service.applyScreeningResult(result)).doesNotThrowAnyException();

        verify(writer, never()).markReservationReleased(any());
    }

    @Test
    void advancingAnUnknownTransferReadsAsNotFound() {
        UUID id = UUID.randomUUID();
        when(transferLookup.find(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.advanceTransfer(id)).isInstanceOf(TransferNotFoundException.class);
    }

    @Test
    void aRefusedReleaseIsAnErrorNamingTheTransferAndTheLedgerStatus() {
        UUID id = UUID.randomUUID();
        Transfer transfer = mock(Transfer.class);
        when(transfer.getId()).thenReturn(id);
        when(transferLookup.find(id)).thenReturn(Optional.of(transfer));
        ScreeningResult result = flagged(id);
        when(writer.applyScreeningFlaggedOrSkip(result)).thenReturn(FlagOutcome.EXPIRED);
        doThrow(new LedgerRejectedException(new TransferSagaStep.Rejection("NOT_FOUND", "no reservation"), null))
                .when(ledgerFunds)
                .releaseReservation(any(), any());

        service.applyScreeningResult(result);

        verify(writer).markReservationReleaseRefused(eq(id), any());
        assertThat(logs.list)
                .extracting(
                        ILoggingEvent::getLevel,
                        ILoggingEvent::getMessage,
                        TransferSagaServiceExpiryAndFlagTest::fieldsOf)
                .containsExactly(
                        tuple(
                                Level.WARN,
                                "flagged transfer failed, its reservation leaves no time to confirm",
                                List.of("transfer.id=" + id)),
                        tuple(
                                Level.ERROR,
                                "reservation release refused by the ledger",
                                List.of("transfer.id=" + id, "ledger.status=NOT_FOUND")));
    }

    @Test
    void aRefusedPostIsAWarningNamingTheLedgerStatus() {
        UUID id = UUID.randomUUID();
        cleared(id);
        doThrow(new LedgerRejectedException(new TransferSagaStep.Rejection("NOT_FOUND", "expired"), null))
                .when(ledgerFunds)
                .postTransfer(any(), any(), any(), any(Money.class));
        when(writer.tryApplyPostingRejected(eq(id), any(), any())).thenReturn(true);

        service.postClearedTransfer(id);

        assertThat(logs.list)
                .extracting(
                        ILoggingEvent::getLevel,
                        ILoggingEvent::getMessage,
                        TransferSagaServiceExpiryAndFlagTest::fieldsOf)
                .containsExactly(
                        tuple(
                                Level.WARN,
                                "transfer failed, post refused by the ledger",
                                List.of("transfer.id=" + id, "ledger.status=NOT_FOUND")),
                        tuple(Level.INFO, "reservation released", List.of("transfer.id=" + id)));
    }

    @Test
    void aClearedResultThatChangesNothingIsLoggedAsSkipped() {
        UUID id = UUID.randomUUID();
        ScreeningResult result = new ScreeningResult(
                UUID.randomUUID(), id, ScreeningDecision.CLEARED, new BigDecimal("0.1000"), List.of());
        when(writer.tryApplyScreeningCleared(result)).thenReturn(false);

        service.applyScreeningResult(result);

        assertThat(logs.list)
                .extracting(
                        ILoggingEvent::getLevel,
                        ILoggingEvent::getMessage,
                        TransferSagaServiceExpiryAndFlagTest::fieldsOf)
                .containsExactly(tuple(Level.INFO, "cleared fraud result skipped", List.of("transfer.id=" + id)));
    }

    @Test
    void aPostedTransferIsLogged() {
        UUID id = UUID.randomUUID();
        cleared(id);
        when(writer.tryApplyPosted(eq(id), any())).thenReturn(true);

        service.postClearedTransfer(id);

        assertThat(logs.list)
                .extracting(
                        ILoggingEvent::getLevel,
                        ILoggingEvent::getMessage,
                        TransferSagaServiceExpiryAndFlagTest::fieldsOf)
                .containsExactly(tuple(Level.INFO, "transfer posted", List.of("transfer.id=" + id)));
    }
}
