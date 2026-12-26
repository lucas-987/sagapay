package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.ScreeningResultIdempotencyPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTransitionPort;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Reads the writer's configuration through Spring's property binding, in a context of its own. */
class TransferSagaTransitionWriterConfigTest {

    private static final Instant EXPIRES_AT = Instant.parse("2030-01-01T00:00:00Z");

    @Test
    void theScreeningDeadlineFollowsTheConfiguredTimeout() {
        TransferTransitionPort transferTransitions = mock(TransferTransitionPort.class);
        TransferSagaStepStorePort transferSagaStepStore = mock(TransferSagaStepStorePort.class);
        UUID transferId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();
        when(transferTransitions.tryAdvanceInitiatedToScreening(transferId, reservationId, EXPIRES_AT))
                .thenReturn(true);
        Transfer transfer = new Transfer(
                transferId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                null,
                Instant.now());

        new ApplicationContextRunner()
                .withBean(TransferLookupPort.class, () -> mock(TransferLookupPort.class))
                .withBean(TransferTransitionPort.class, () -> transferTransitions)
                .withBean(TransferSagaStepStorePort.class, () -> transferSagaStepStore)
                .withBean(
                        OutgoingTransferEventPublishingPort.class,
                        () -> mock(OutgoingTransferEventPublishingPort.class))
                .withBean(ScreeningResultIdempotencyPort.class, () -> mock(ScreeningResultIdempotencyPort.class))
                .withBean(Clock.class, Clock::systemUTC)
                .withBean(
                        TransferSagaSettings.class,
                        () -> new TransferSagaSettings(5000, 2500, 120000, 5000, 100, 100, 1, 30000, 500))
                .withBean(TransferSagaTransitionWriter.class)
                .run(context -> {
                    Instant before = Instant.now();
                    context.getBean(TransferSagaTransitionWriter.class)
                            .tryApplyFundsReserved(transferId, transfer, reservationId, EXPIRES_AT);
                    Instant after = Instant.now();

                    ArgumentCaptor<TransferSagaStep> saved = ArgumentCaptor.forClass(TransferSagaStep.class);
                    verify(transferSagaStepStore, times(2)).save(saved.capture());
                    TransferSagaStep screen = saved.getAllValues().get(1);
                    assertThat(screen).isInstanceOf(TransferSagaStep.Screen.Opened.class);
                    assertThat(((TransferSagaStep.Screen.Opened) screen).deadline())
                            .isBetween(before.plusMillis(2500), after.plusMillis(2500));
                });
    }

    @Test
    void theConfirmationDeadlineFollowsTheConfiguredWindow() {
        TransferLookupPort transferLookup = mock(TransferLookupPort.class);
        TransferTransitionPort transferTransitions = mock(TransferTransitionPort.class);
        TransferSagaStepStorePort transferSagaStepStore = mock(TransferSagaStepStorePort.class);
        ScreeningResultIdempotencyPort screeningResultIdempotency = mock(ScreeningResultIdempotencyPort.class);
        UUID transferId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        BigDecimal score = new BigDecimal("0.9000");
        List<String> reasons = List.of("VELOCITY");
        when(screeningResultIdempotency.tryMarkProcessed(eventId, "orchestrator-fraud"))
                .thenReturn(true);
        Transfer screening = mock(Transfer.class);
        when(screening.getId()).thenReturn(transferId);
        when(screening.getSenderId()).thenReturn(UUID.randomUUID());
        when(screening.getRecipientId()).thenReturn(UUID.randomUUID());
        when(screening.getAmount()).thenReturn(BigDecimal.TEN);
        when(screening.getCurrency()).thenReturn("EUR");
        when(screening.getStatus()).thenReturn(TransferStatus.SCREENING);
        when(screening.getReservationExpiresAt()).thenReturn(Instant.now().plusSeconds(3600));
        when(transferLookup.find(transferId)).thenReturn(Optional.of(screening));
        when(transferTransitions.tryAdvanceScreeningToBlocked(eq(transferId), eq(score), eq(reasons), any()))
                .thenReturn(true);

        new ApplicationContextRunner()
                .withBean(TransferLookupPort.class, () -> transferLookup)
                .withBean(TransferTransitionPort.class, () -> transferTransitions)
                .withBean(TransferSagaStepStorePort.class, () -> transferSagaStepStore)
                .withBean(
                        OutgoingTransferEventPublishingPort.class,
                        () -> mock(OutgoingTransferEventPublishingPort.class))
                .withBean(ScreeningResultIdempotencyPort.class, () -> screeningResultIdempotency)
                .withBean(Clock.class, Clock::systemUTC)
                .withBean(
                        TransferSagaSettings.class,
                        () -> new TransferSagaSettings(5000, 10000, 2500, 5000, 100, 100, 1, 30000, 500))
                .withBean(TransferSagaTransitionWriter.class)
                .run(context -> {
                    Instant before = Instant.now();
                    context.getBean(TransferSagaTransitionWriter.class)
                            .applyScreeningFlaggedOrSkip(new ScreeningResult(
                                    eventId, transferId, ScreeningDecision.FLAGGED, score, reasons));
                    Instant after = Instant.now();

                    ArgumentCaptor<TransferSagaStep> saved = ArgumentCaptor.forClass(TransferSagaStep.class);
                    verify(transferSagaStepStore).save(saved.capture());
                    assertThat(saved.getValue()).isInstanceOf(TransferSagaStep.Confirm.Opened.class);
                    assertThat(((TransferSagaStep.Confirm.Opened) saved.getValue()).deadline())
                            .isBetween(before.plusMillis(2500), after.plusMillis(2500));
                });
    }
}
