package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.EventPayloads;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferJpaRepository;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferNotFoundException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationCodeInvalidException;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationExpiredException;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferAmountNotPositiveException;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferIdempotencyKeyReusedException;
import dev.treyer.sagapay.orchestrator.domain.TransferNotBlockedException;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({TestcontainersConfiguration.class, TransferSagaServiceTest.FakeLedgerFundsPortConfig.class})
@SpringBootTest(properties = {"saga.expiry.interval-ms=3600000", "saga.resumption.interval-ms=3600000"})
@ExtendWith(OutputCaptureExtension.class)
class TransferSagaServiceTest {

    @Autowired
    private TransferSagaService transferSagaService;

    @Autowired
    private TransferJpaRepository transferRepository;

    @Autowired
    private TransferSagaStepStorePort transferSagaStepStore;

    @Autowired
    private FakeLedgerFundsPort fakeLedgerFundsPort;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransferSagaTransitionWriter writer;

    @BeforeEach
    void resetFakeLedger() {
        fakeLedgerFundsPort.reset();
    }

    private final UUID senderId = UUID.randomUUID();
    private final UUID senderAccountId = UUID.randomUUID();
    private final UUID recipientId = UUID.randomUUID();
    private final UUID recipientAccountId = UUID.randomUUID();
    private final Money amount = Money.newInstance("80.00", "EUR");

    private Transfer initiate(UUID idempotencyKey) {
        return transferSagaService
                .initiateTransfer(
                        senderId, senderAccountId, recipientId, recipientAccountId, amount, idempotencyKey, null)
                .transfer();
    }

    /** Reserved, then cleared by fraud, without posting. */
    private Transfer clearedTransfer() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        writer.tryApplyScreeningCleared(cleared(transfer.getId(), UUID.randomUUID()));
        return transfer;
    }

    private int processedEventCount(UUID eventId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from processed_events where event_id = ?", Integer.class, eventId);
    }

    private static ScreeningResult cleared(UUID transferId, UUID eventId) {
        return new ScreeningResult(
                eventId, transferId, ScreeningDecision.CLEARED, new BigDecimal("0.1500"), List.of("AMOUNT_ROUND"));
    }

    private String failedEventReasonFor(UUID transferId) {
        byte[] payload = jdbcTemplate
                .queryForList(
                        "select payload from outbox where aggregate_id = ? and event_type = 'TransferFailed.v1'",
                        byte[].class,
                        transferId)
                .getFirst();
        return ((TransferFailed) EventPayloads.decode(payload)).getReason().name();
    }

    private List<String> eventTypesFor(UUID transferId) {
        return jdbcTemplate.queryForList(
                "select event_type from outbox where aggregate_id = ? order by created_at", String.class, transferId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0000", "-1.0000"})
    @DisplayName("A transfer whose amount is not above zero is refused before anything is stored")
    void refusesATransferWhoseAmountIsNotAboveZero(String written) {
        Money notPositive = Money.newInstance(new BigDecimal(written), "EUR");

        assertThatThrownBy(() -> transferSagaService.initiateTransfer(
                        senderId,
                        senderAccountId,
                        recipientId,
                        recipientAccountId,
                        notPositive,
                        UUID.randomUUID(),
                        null))
                .isExactlyInstanceOf(TransferAmountNotPositiveException.class)
                .hasMessage("the amount of a transfer must be above zero: " + written);
        assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from transfers where sender_id = ?", Integer.class, senderId))
                .isZero();
    }

    @Test
    void initiateTransferWritesInitiatedAndOutboxInOneTransaction() {
        Transfer transfer = initiate(UUID.randomUUID());

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.INITIATED);
        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1");
    }

    @Test
    @Tag("M3-S01")
    @DisplayName("A reserved transfer waits for its screening result before any money moves")
    void reservedTransferWaitsForItsScreeningResult() {
        UUID reservationId = UUID.randomUUID();
        fakeLedgerFundsPort.willReserve(
                new TransferReservationResult.Ok(reservationId, Instant.now().plusSeconds(300)));
        Transfer transfer = initiate(UUID.randomUUID());

        Instant before = Instant.now();
        transferSagaService.advanceTransfer(transfer.getId());
        Instant after = Instant.now();

        Transfer reloaded = transferRepository.findById(transfer.getId()).orElseThrow();
        List<TransferSagaStep> steps = transferSagaStepStore.listStepsOfTransfer(transfer.getId());
        // The column keeps microseconds: one microsecond of rounding either way.
        assertThat(steps)
                .filteredOn(TransferSagaStep.Screen.Opened.class::isInstance)
                .singleElement()
                .isInstanceOfSatisfying(
                        TransferSagaStep.Screen.Opened.class,
                        screen -> assertThat(screen.deadline())
                                .isBetween(
                                        before.plusMillis(10_000).minus(1, ChronoUnit.MICROS),
                                        after.plusMillis(10_000).plus(1, ChronoUnit.MICROS)));
        assertThat(reloaded.getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(reloaded.getReservationId()).isEqualTo(reservationId);
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY");
        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1", "FundsReserved.v1");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
    }

    @Test
    void theRecipientOfTheTransferIsReservedAndThenPosted() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        assertThat(fakeLedgerFundsPort.reservedRecipient()).isEqualTo(recipientAccountId);

        transferSagaService.applyScreeningResult(cleared(transfer.getId(), UUID.randomUUID()));

        assertThat(fakeLedgerFundsPort.postedRecipient()).isEqualTo(recipientAccountId);
    }

    @Test
    @Tag("M3-S02")
    @DisplayName("A cleared transfer is posted once")
    void clearedTransferIsPostedOnce() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());

        transferSagaService.applyScreeningResult(new ScreeningResult(
                UUID.randomUUID(),
                transfer.getId(),
                ScreeningDecision.CLEARED,
                new BigDecimal("0.1500"),
                List.of("AMOUNT_ROUND", "NEW_RECIPIENT")));

        Transfer after = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(TransferStatus.POSTED);
        assertThat(after.getScreeningScore()).isEqualByComparingTo("0.1500");
        assertThat(after.getScreeningReasons()).containsExactly("AMOUNT_ROUND", "NEW_RECIPIENT");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(1);
        assertThat(eventTypesFor(transfer.getId()))
                .containsExactly("TransferInitiated.v1", "FundsReserved.v1", "TransferPosted.v1");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST OK");
        assertThat(transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .filteredOn(TransferSagaStep.Screen.Cleared.class::isInstance)
                .singleElement()
                .isInstanceOfSatisfying(TransferSagaStep.Screen.Cleared.class, step -> {
                    assertThat(step.score()).isEqualByComparingTo("0.1500");
                    assertThat(step.reasons()).containsExactly("AMOUNT_ROUND", "NEW_RECIPIENT");
                });
    }

    @Test
    void theSameResultAppliedTwiceIsAppliedOnce() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        ScreeningResult result = cleared(transfer.getId(), UUID.randomUUID());

        transferSagaService.applyScreeningResult(result);
        transferSagaService.applyScreeningResult(result);

        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(1);
        assertThat(eventTypesFor(transfer.getId())).containsOnlyOnce("TransferPosted.v1");
    }

    @Test
    void aResultForATransferNoLongerScreenedIsRecordedAndNothingElseHappens() {
        Transfer transfer = initiate(UUID.randomUUID()); // INITIATED, never reserved
        UUID eventId = UUID.randomUUID();

        transferSagaService.applyScreeningResult(cleared(transfer.getId(), eventId));

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.INITIATED);
        assertThat(stepsFor(transfer.getId())).isEmpty();
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(processedEventCount(eventId)).isEqualTo(1);
    }

    private static ScreeningResult flagged(UUID transferId, UUID eventId) {
        return new ScreeningResult(
                eventId,
                transferId,
                ScreeningDecision.FLAGGED,
                new BigDecimal("0.9000"),
                List.of("VELOCITY", "NEW_RECIPIENT"));
    }

    @Test
    @Tag("M3-S21")
    @DisplayName("A flagged transfer is blocked with its money held")
    void flaggedTransferIsBlockedWithItsMoneyHeld() {
        UUID reservationId = UUID.randomUUID();
        fakeLedgerFundsPort.willReserve(
                new TransferReservationResult.Ok(reservationId, Instant.now().plusSeconds(300)));
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());

        Instant before = Instant.now();
        transferSagaService.applyScreeningResult(flagged(transfer.getId(), UUID.randomUUID()));
        Instant after = Instant.now();

        Transfer reloaded = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TransferStatus.BLOCKED);
        assertThat(reloaded.getReservationId()).isEqualTo(reservationId);
        assertThat(reloaded.getScreeningScore()).isEqualByComparingTo("0.9000");
        assertThat(reloaded.getScreeningReasons()).containsExactly("VELOCITY", "NEW_RECIPIENT");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY");
        TransferSagaStep.Confirm.Opened blockStep = TransferSagaStep.findOpenedConfirmation(
                        transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .orElseThrow();
        // The column keeps microseconds: one microsecond of rounding either way.
        assertThat(blockStep.deadline())
                .isBetween(
                        before.plusMillis(120_000).minus(1, ChronoUnit.MICROS),
                        after.plusMillis(120_000).plus(1, ChronoUnit.MICROS));
        assertThat(blockStep.score()).isEqualByComparingTo("0.9000");
        assertThat(blockStep.reasons()).containsExactly("VELOCITY", "NEW_RECIPIENT");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(fakeLedgerFundsPort.releaseCalls()).isEmpty();
        assertThat(eventTypesFor(transfer.getId()))
                .containsExactly("TransferInitiated.v1", "FundsReserved.v1", "TransferBlocked.v1");
    }

    @Test
    void aTransferNotScreenedYetHasNoDecision() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getScreeningDecision())
                .isNull();
    }

    @Test
    void aClearedTransferKeepsItsDecision() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        transferSagaService.applyScreeningResult(cleared(transfer.getId(), UUID.randomUUID()));

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getScreeningDecision())
                .isEqualTo(ScreeningDecision.CLEARED);
    }

    @Test
    void theSameFlaggedResultAppliedTwiceIsHandledOnce() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        ScreeningResult result = flagged(transfer.getId(), UUID.randomUUID());

        transferSagaService.applyScreeningResult(result);
        transferSagaService.applyScreeningResult(result);

        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY");
        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.BLOCKED);
    }

    @Test
    void aClearedResultAfterAFlaggedOneChangesNothing() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        transferSagaService.applyScreeningResult(flagged(transfer.getId(), UUID.randomUUID()));
        UUID laterEventId = UUID.randomUUID();

        transferSagaService.applyScreeningResult(cleared(transfer.getId(), laterEventId));

        Transfer reloaded = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TransferStatus.BLOCKED);
        assertThat(reloaded.getScreeningScore()).isEqualByComparingTo("0.9000");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(processedEventCount(laterEventId)).isEqualTo(1);
    }

    @Test
    void aFlaggedResultAfterAClearedOneChangesNothing() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        transferSagaService.applyScreeningResult(cleared(transfer.getId(), UUID.randomUUID()));
        UUID laterEventId = UUID.randomUUID();

        transferSagaService.applyScreeningResult(flagged(transfer.getId(), laterEventId));

        Transfer reloaded = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TransferStatus.POSTED);
        assertThat(reloaded.getScreeningScore()).isEqualByComparingTo("0.1500");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST OK");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(1);
        assertThat(processedEventCount(laterEventId)).isEqualTo(1);
    }

    @Test
    void aFlaggedResultForATransferNoLongerScreenedIsRecordedAndIgnored() {
        Transfer transfer = initiate(UUID.randomUUID()); // INITIATED, never reserved
        UUID eventId = UUID.randomUUID();

        transferSagaService.applyScreeningResult(flagged(transfer.getId(), eventId));

        Transfer reloaded = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TransferStatus.INITIATED);
        assertThat(reloaded.getScreeningScore()).isNull();
        assertThat(stepsFor(transfer.getId())).isEmpty();
        assertThat(processedEventCount(eventId)).isEqualTo(1);
    }

    @Test
    void ledgerUnavailableAtPostingLeavesTheClearedTransferForTheResumptionJob() {
        fakeLedgerFundsPort.willFailPost(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());

        transferSagaService.applyScreeningResult(cleared(transfer.getId(), UUID.randomUUID()));

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.CLEARED);
        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1", "FundsReserved.v1");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK");
    }

    @Test
    void reservingATransferAlreadyMovedOnChangesNothing() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId()); // SCREENING

        boolean applied = writer.tryApplyFundsReserved(
                transfer.getId(), transfer, UUID.randomUUID(), Instant.now().plusSeconds(300));

        assertThat(applied).isFalse();
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY");
        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1", "FundsReserved.v1");
    }

    @Test
    void postingATransferThatIsNotClearedChangesNothing() {
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId()); // SCREENING

        boolean applied = writer.tryApplyPosted(transfer.getId(), transfer);

        assertThat(applied).isFalse();
        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.SCREENING);
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY");
        assertThat(eventTypesFor(transfer.getId())).doesNotContain("TransferPosted.v1");
    }

    @Test
    void insufficientFundsFailsWithoutEverCallingPostTransfer() {
        fakeLedgerFundsPort.willReserve(new TransferReservationResult.InsufficientFunds());

        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.FAILED);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(failedEventReasonFor(transfer.getId())).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .singleElement()
                .isInstanceOfSatisfying(
                        TransferSagaStep.Reserve.Rejected.class,
                        step -> assertThat(step.rejection()).isNull());
    }

    @Test
    void sameIdempotencyKeyTwiceReturnsTheExistingTransfer() {
        UUID idempotencyKey = UUID.randomUUID();

        var first = transferSagaService.initiateTransfer(
                senderId, senderAccountId, recipientId, recipientAccountId, amount, idempotencyKey, null);
        var second = transferSagaService.initiateTransfer(
                senderId, senderAccountId, recipientId, recipientAccountId, amount, idempotencyKey, null);

        assertThat(first.created()).isTrue();
        assertThat(second.created()).isFalse();
        assertThat(second.transfer().getId()).isEqualTo(first.transfer().getId());
        assertThat(eventTypesFor(first.transfer().getId())).containsExactly("TransferInitiated.v1");
    }

    @Test
    void sameIdempotencyKeyWithADifferentAmountIsRefusedAndWritesNothing() {
        UUID idempotencyKey = UUID.randomUUID();
        Transfer first = initiate(idempotencyKey);

        assertThatThrownBy(() -> transferSagaService.initiateTransfer(
                        senderId,
                        senderAccountId,
                        recipientId,
                        recipientAccountId,
                        Money.newInstance("80.01", "EUR"),
                        idempotencyKey,
                        null))
                .isInstanceOf(TransferIdempotencyKeyReusedException.class)
                .hasMessage("idempotency key " + idempotencyKey + " was already used for a different transfer");

        assertThat(eventTypesFor(first.getId())).containsExactly("TransferInitiated.v1");
        assertThat(transferRepository.findById(first.getId()).orElseThrow().getAmount())
                .isEqualByComparingTo("80.00");
    }

    @Test
    void postClearedTransferIsANoOpWhenTheTransferIsNotCleared() {
        Transfer transfer = initiate(UUID.randomUUID()); // still INITIATED

        transferSagaService.postClearedTransfer(transfer.getId());

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.INITIATED);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
    }

    @Test
    void reserveRejectedByTheLedgerFailsTheTransferInsteadOfLeavingItInitiated() {
        fakeLedgerFundsPort.willFailReserve(
                new LedgerRejectedException(new TransferSagaStep.Rejection("NOT_FOUND", "unknown account"), null));

        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());

        Transfer after = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.getFailureReason()).isEqualTo(TransferFailureReason.RESERVE_REJECTED);
        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1", "TransferFailed.v1");
        assertThat(failedEventReasonFor(transfer.getId())).isEqualTo("RESERVE_REJECTED");
        assertThat(transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .singleElement()
                .isInstanceOfSatisfying(
                        TransferSagaStep.Reserve.Rejected.class,
                        step -> assertThat(step.rejection())
                                .isEqualTo(new TransferSagaStep.Rejection("NOT_FOUND", "unknown account")));
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
    }

    private List<String> stepsFor(UUID transferId) {
        return transferSagaStepStore.listStepsOfTransfer(transferId).stream()
                .map(step -> step.getName() + " " + step.getOutcome())
                .toList();
    }

    @Test
    @Tag("M3-S34")
    @DisplayName("A refused posting fails the transfer and releases its reservation")
    void postRejectedByTheLedgerFailsTheTransferAndReleasesTheReservation() {
        UUID reservationId = UUID.randomUUID();
        fakeLedgerFundsPort.willReserve(
                new TransferReservationResult.Ok(reservationId, Instant.now().plusSeconds(300)));
        fakeLedgerFundsPort.willFailPost(new LedgerRejectedException(
                new TransferSagaStep.Rejection("NOT_FOUND", "no matching reservation"), null));
        Transfer transfer = clearedTransfer();

        transferSagaService.postClearedTransfer(transfer.getId());

        Transfer after = transferRepository.findById(transfer.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.getFailureReason()).isEqualTo(TransferFailureReason.POST_REJECTED);
        assertThat(eventTypesFor(transfer.getId()))
                .containsExactly("TransferInitiated.v1", "FundsReserved.v1", "TransferFailed.v1");
        assertThat(failedEventReasonFor(transfer.getId())).isEqualTo("POST_REJECTED");
        assertThat(fakeLedgerFundsPort.releaseCalls()).containsExactly(reservationId);
        assertThat(stepsFor(transfer.getId()))
                .containsExactly(
                        "RESERVE OK",
                        "SCREEN RETRY",
                        "SCREEN OK",
                        "POST FAILED",
                        "RELEASE RETRY",
                        "RELEASE COMPENSATED");
        assertThat(transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .filteredOn(TransferSagaStep.Post.Rejected.class::isInstance)
                .singleElement()
                .isInstanceOfSatisfying(
                        TransferSagaStep.Post.Rejected.class,
                        step -> assertThat(step.rejection())
                                .isEqualTo(new TransferSagaStep.Rejection("NOT_FOUND", "no matching reservation")));
    }

    @Test
    void releaseUnavailableLeavesTheFailedTransferWithAPendingRelease() {
        fakeLedgerFundsPort.willFailPost(new LedgerRejectedException(
                new TransferSagaStep.Rejection("NOT_FOUND", "no matching reservation"), null));
        fakeLedgerFundsPort.willFailRelease(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        Transfer transfer = clearedTransfer();

        transferSagaService.postClearedTransfer(transfer.getId());
        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.FAILED);
        assertThat(eventTypesFor(transfer.getId())).containsOnlyOnce("TransferFailed.v1");
        assertThat(stepsFor(transfer.getId())).last().isEqualTo("RELEASE RETRY");
    }

    @Test
    void releaseRefusedEndsTheStepWithTheLedgersAnswer() {
        fakeLedgerFundsPort.willFailPost(new LedgerRejectedException(
                new TransferSagaStep.Rejection("NOT_FOUND", "no matching reservation"), null));
        fakeLedgerFundsPort.willFailRelease(new LedgerRejectedException(
                new TransferSagaStep.Rejection("INVALID_ARGUMENT", "bad reservation id"), null));

        Transfer transfer = clearedTransfer();
        transferSagaService.postClearedTransfer(transfer.getId());

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.FAILED);
        assertThat(stepsFor(transfer.getId()))
                .containsExactly(
                        "RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST FAILED", "RELEASE RETRY", "RELEASE FAILED");
        assertThat(transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .last()
                .isInstanceOfSatisfying(
                        TransferSagaStep.Release.Rejected.class,
                        step -> assertThat(step.rejection())
                                .isEqualTo(new TransferSagaStep.Rejection("INVALID_ARGUMENT", "bad reservation id")));
    }

    @Test
    void failAndReleaseDoesNothingWhenAnotherActorMovedTheTransferFirst() {
        Transfer transfer = clearedTransfer();
        transferSagaService.postClearedTransfer(transfer.getId()); // POSTED

        boolean applied = writer.tryApplyPostingRejected(
                transfer.getId(), transfer, new TransferSagaStep.Rejection("NOT_FOUND", "gone"));

        assertThat(applied).isFalse();
        assertThat(eventTypesFor(transfer.getId())).doesNotContain("TransferFailed.v1");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST OK");
    }

    @Test
    void aReservationRefusalDoesNothingWhenAnotherActorMovedTheTransferFirst() {
        Transfer transfer = clearedTransfer();
        transferSagaService.postClearedTransfer(transfer.getId()); // POSTED

        boolean applied = writer.tryApplyReservationRejected(
                transfer.getId(), transfer, new TransferSagaStep.Rejection("NOT_FOUND", "gone"));

        assertThat(applied).isFalse();
        assertThat(eventTypesFor(transfer.getId())).doesNotContain("TransferFailed.v1");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST OK");
    }

    @Test
    void aReservationRefusedAfterAnotherActorMovedTheTransferIsIgnored(CapturedOutput output) {
        fakeLedgerFundsPort.willFailReserve(
                new LedgerRejectedException(new TransferSagaStep.Rejection("NOT_FOUND", "unknown account"), null));
        Transfer transfer = initiate(UUID.randomUUID());
        fakeLedgerFundsPort.beforeReservationAnswer(() -> jdbcTemplate.update(
                "update transfers set status = 'FAILED', failure_reason = 'RESERVE_REJECTED' where id = ?",
                transfer.getId()));

        transferSagaService.advanceTransfer(transfer.getId());

        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1");
        assertThat(stepsFor(transfer.getId())).isEmpty();
        assertThat(output.getAll()).doesNotContain("transfer failed, reservation refused by the ledger");
    }

    @Test
    void aPostRefusedAfterAnotherActorMovedTheTransferIsIgnoredAndReleasesNothing(CapturedOutput output) {
        fakeLedgerFundsPort.willFailPost(new LedgerRejectedException(
                new TransferSagaStep.Rejection("NOT_FOUND", "no matching reservation"), null));
        Transfer transfer = clearedTransfer();
        fakeLedgerFundsPort.beforePostAnswer(() -> jdbcTemplate.update(
                "update transfers set status = 'FAILED', failure_reason = 'POST_REJECTED' where id = ?",
                transfer.getId()));

        transferSagaService.postClearedTransfer(transfer.getId());

        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK");
        assertThat(fakeLedgerFundsPort.releaseCalls()).isEmpty();
        assertThat(output.getAll()).doesNotContain("transfer failed, post refused by the ledger");
    }

    @Test
    void insufficientFundsDoNothingWhenAnotherActorMovedTheTransferFirst() {
        Transfer transfer = clearedTransfer();
        transferSagaService.postClearedTransfer(transfer.getId()); // POSTED

        assertThat(writer.tryApplyInsufficientFunds(transfer.getId(), transfer)).isFalse();

        assertThat(eventTypesFor(transfer.getId())).doesNotContain("TransferFailed.v1");
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST OK");
    }

    @Test
    void ledgerUnavailableLeavesTheTransferInitiatedForTheResumptionJob() {
        fakeLedgerFundsPort.willFailReserve(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        Transfer transfer = initiate(UUID.randomUUID());

        transferSagaService.advanceTransfer(transfer.getId());
        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.INITIATED);
        assertThat(eventTypesFor(transfer.getId())).containsExactly("TransferInitiated.v1");
    }

    /** Reserved, then the deadline of its screening wait moved {@code offsetSeconds} from now. */
    private Transfer screeningTransferWithDeadline(UUID reservationId, long offsetSeconds) {
        fakeLedgerFundsPort.willReserve(
                new TransferReservationResult.Ok(reservationId, Instant.now().plusSeconds(300)));
        Transfer transfer = initiate(UUID.randomUUID());
        transferSagaService.advanceTransfer(transfer.getId());
        moveOpenWaitDeadline(transfer.getId(), "SCREEN", offsetSeconds);
        return transfer;
    }

    private Transfer blockedTransferWithDeadline(UUID reservationId, long offsetSeconds) {
        Transfer transfer = screeningTransferWithDeadline(reservationId, 3600);
        transferSagaService.applyScreeningResult(flagged(transfer.getId(), UUID.randomUUID()));
        moveOpenWaitDeadline(transfer.getId(), "CONFIRM", offsetSeconds);
        return transfer;
    }

    private void moveOpenWaitDeadline(UUID transferId, String step, long offsetSeconds) {
        jdbcTemplate.update("""
                update saga_steps set deadline = now() + make_interval(secs => ?)
                where transfer_id = ? and step = ? and outcome = 'RETRY'
                """, offsetSeconds, transferId, step);
    }

    private Transfer reload(Transfer transfer) {
        return transferRepository.findById(transfer.getId()).orElseThrow();
    }

    @Test
    @Tag("M3-S30")
    @DisplayName("A transfer fraud never answers fails and its reservation is released")
    void screeningTransferPastItsDeadlineFailsAndItsReservationIsReleased() {
        UUID reservationId = UUID.randomUUID();
        Transfer transfer = screeningTransferWithDeadline(reservationId, -1);

        int ended = transferSagaService.expireOverdueTransfers();

        Transfer after = reload(transfer);
        assertThat(ended).isEqualTo(1);
        assertThat(after.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.getFailureReason()).isEqualTo(TransferFailureReason.SCREENING_TIMEOUT);
        assertThat(eventTypesFor(transfer.getId()))
                .containsExactly("TransferInitiated.v1", "FundsReserved.v1", "TransferFailed.v1");
        assertThat(failedEventReasonFor(transfer.getId())).isEqualTo("SCREENING_TIMEOUT");
        assertThat(fakeLedgerFundsPort.releaseCalls()).containsExactly(reservationId);
        assertThat(stepsFor(transfer.getId()))
                .containsExactly("RESERVE OK", "SCREEN RETRY", "RELEASE RETRY", "RELEASE COMPENSATED");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
    }

    @Test
    @Tag("M3-S31")
    @DisplayName("A blocked transfer left past its window fails and its reservation is released")
    void blockedTransferPastItsWindowFailsAndItsReservationIsReleased() {
        UUID reservationId = UUID.randomUUID();
        Transfer transfer = blockedTransferWithDeadline(reservationId, -1);

        int ended = transferSagaService.expireOverdueTransfers();

        Transfer after = reload(transfer);
        assertThat(ended).isEqualTo(1);
        assertThat(after.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.getFailureReason()).isEqualTo(TransferFailureReason.VERIFICATION_EXPIRED);
        assertThat(eventTypesFor(transfer.getId()))
                .containsExactly("TransferInitiated.v1", "FundsReserved.v1", "TransferBlocked.v1", "TransferFailed.v1");
        assertThat(failedEventReasonFor(transfer.getId())).isEqualTo("VERIFICATION_EXPIRED");
        assertThat(fakeLedgerFundsPort.releaseCalls()).containsExactly(reservationId);
        assertThat(stepsFor(transfer.getId()))
                .containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY", "RELEASE RETRY", "RELEASE COMPENSATED");
    }

    @Test
    @Tag("M3-S32")
    @DisplayName("Transfers before their deadline are left alone")
    void transfersBeforeTheirDeadlineAreLeftAlone() {
        Transfer screening = screeningTransferWithDeadline(UUID.randomUUID(), 3600);
        Transfer blocked = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        int ended = transferSagaService.expireOverdueTransfers();

        assertThat(ended).isZero();
        assertThat(reload(screening).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(reload(blocked).getStatus()).isEqualTo(TransferStatus.BLOCKED);
        assertThat(stepsFor(screening.getId())).containsExactly("RESERVE OK", "SCREEN RETRY");
        assertThat(stepsFor(blocked.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY");
        assertThat(eventTypesFor(screening.getId())).doesNotContain("TransferFailed.v1");
        assertThat(eventTypesFor(blocked.getId())).doesNotContain("TransferFailed.v1");
        assertThat(fakeLedgerFundsPort.releaseCalls()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
            value = ScreeningDecision.class,
            names = {"CLEARED", "FLAGGED"})
    @Tag("M3-S49")
    @DisplayName("A screening result arriving past the deadline is ignored before the expiry job runs")
    void screeningResultPastTheDeadlineChangesNothingAndTheExpiryJobStillFailsTheTransfer(ScreeningDecision decision) {
        Transfer transfer = screeningTransferWithDeadline(UUID.randomUUID(), -1);
        UUID eventId = UUID.randomUUID();
        ScreeningResult late = decision == ScreeningDecision.CLEARED
                ? cleared(transfer.getId(), eventId)
                : flagged(transfer.getId(), eventId);

        transferSagaService.applyScreeningResult(late);

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(reload(transfer).getScreeningScore()).isNull();
        assertThat(processedEventCount(eventId)).isEqualTo(1);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();

        transferSagaService.expireOverdueTransfers();

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(reload(transfer).getFailureReason()).isEqualTo(TransferFailureReason.SCREENING_TIMEOUT);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
            value = ScreeningDecision.class,
            names = {"CLEARED", "FLAGGED"})
    @Tag("M3-S33")
    @DisplayName("A screening result arriving after the timeout is ignored")
    void screeningResultAfterTheTimeoutIsRecordedAndIgnored(ScreeningDecision decision) {
        Transfer transfer = screeningTransferWithDeadline(UUID.randomUUID(), -1);
        transferSagaService.expireOverdueTransfers();
        UUID eventId = UUID.randomUUID();
        ScreeningResult late = decision == ScreeningDecision.CLEARED
                ? cleared(transfer.getId(), eventId)
                : flagged(transfer.getId(), eventId);

        transferSagaService.applyScreeningResult(late);

        Transfer after = reload(transfer);
        assertThat(after.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.getFailureReason()).isEqualTo(TransferFailureReason.SCREENING_TIMEOUT);
        assertThat(after.getScreeningScore()).isNull();
        assertThat(processedEventCount(eventId)).isEqualTo(1);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(stepsFor(transfer.getId()))
                .containsExactly("RESERVE OK", "SCREEN RETRY", "RELEASE RETRY", "RELEASE COMPENSATED");
        assertThat(eventTypesFor(transfer.getId())).containsOnlyOnce("TransferFailed.v1");
    }

    @Test
    void expiryStopsAtTheFirstUnavailableLedgerCallAndTheNextRunEndsTheRest() {
        Transfer first = screeningTransferWithDeadline(UUID.randomUUID(), -2);
        Transfer second = screeningTransferWithDeadline(UUID.randomUUID(), -1);
        fakeLedgerFundsPort.willFailRelease(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        int ended = transferSagaService.expireOverdueTransfers();

        assertThat(ended).isEqualTo(1);
        assertThat(fakeLedgerFundsPort.releaseCalls()).hasSize(1);
        assertThat(reload(first).getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(stepsFor(first.getId())).last().isEqualTo("RELEASE RETRY");
        assertThat(reload(second).getStatus()).isEqualTo(TransferStatus.SCREENING);

        fakeLedgerFundsPort.reset(); // ledger back
        int endedNext = transferSagaService.expireOverdueTransfers();

        assertThat(endedNext).isEqualTo(1);
        assertThat(reload(first).getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(reload(second).getStatus()).isEqualTo(TransferStatus.FAILED);
    }

    @Test
    void releaseRefusedAfterATimeoutEndsTheReleaseStepWithTheLedgersAnswer() {
        fakeLedgerFundsPort.willFailRelease(
                new LedgerRejectedException(new TransferSagaStep.Rejection("NOT_FOUND", "reservation expired"), null));
        Transfer transfer = screeningTransferWithDeadline(UUID.randomUUID(), -1);

        transferSagaService.expireOverdueTransfers();

        assertThat(stepsFor(transfer.getId()))
                .containsExactly("RESERVE OK", "SCREEN RETRY", "RELEASE RETRY", "RELEASE FAILED");
        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.FAILED);
    }

    @Test
    void timingOutATransferAnotherActorMovedOnChangesNothing() {
        Transfer transfer = screeningTransferWithDeadline(UUID.randomUUID(), 3600);
        transferSagaService.applyScreeningResult(cleared(transfer.getId(), UUID.randomUUID())); // POSTED

        boolean applied = writer.tryApplyScreeningTimedOut(transfer.getId(), transfer);

        assertThat(applied).isFalse();
        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.POSTED);
        assertThat(eventTypesFor(transfer.getId())).doesNotContain("TransferFailed.v1");
        assertThat(stepsFor(transfer.getId())).doesNotContain("RELEASE RETRY");
    }

    private final List<UUID> windowsClosedByTheTest = new java.util.ArrayList<>();

    private static final String VERIFICATION_CODE = "test-verification-code";

    private Instant confirmationDeadline(UUID transferId) {
        return jdbcTemplate
                .queryForObject(
                        "select deadline from saga_steps where transfer_id = ? and step = 'CONFIRM' and outcome = 'RETRY'",
                        java.sql.Timestamp.class,
                        transferId)
                .toInstant();
    }

    /** The expiry tests expect no other overdue transfer: {@link #reopenWindowsClosedByTheTest} undoes it. */
    private Transfer blockedPastItsDeadline() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), -1);
        windowsClosedByTheTest.add(transfer.getId());
        return transfer;
    }

    @AfterEach
    void reopenWindowsClosedByTheTest() {
        windowsClosedByTheTest.forEach(id -> moveOpenWaitDeadline(id, "CONFIRM", 3600));
        windowsClosedByTheTest.clear();
    }

    private Transfer transferInState(String state) {
        return switch (state) {
            case "FAILED_EXPIRED" -> {
                Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);
                writer.tryApplyConfirmationExpired(transfer.getId(), transfer);
                yield transfer;
            }
            case "BLOCKED_PAST_DEADLINE" -> blockedPastItsDeadline();
            case "POSTED" -> {
                Transfer transfer = clearedTransfer();
                transferSagaService.postClearedTransfer(transfer.getId());
                yield transfer;
            }
            case "SCREENING" -> screeningTransferWithDeadline(UUID.randomUUID(), 3600);
            case "FAILED_INSUFFICIENT_FUNDS" -> {
                fakeLedgerFundsPort.willReserve(new TransferReservationResult.InsufficientFunds());
                Transfer transfer = initiate(UUID.randomUUID());
                transferSagaService.advanceTransfer(transfer.getId());
                yield transfer;
            }
            default -> throw new IllegalArgumentException(state);
        };
    }

    @Test
    @Tag("M3-S23")
    @DisplayName("Confirming in time posts the transfer on the same reservation")
    void confirmingInTimePostsTheTransferOnTheSameReservation() {
        UUID reservationId = UUID.randomUUID();
        Transfer transfer = blockedTransferWithDeadline(reservationId, 3600);

        Transfer confirmed =
                transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE);

        assertThat(confirmed.getStatus()).isEqualTo(TransferStatus.CLEARED);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(stepsFor(transfer.getId()))
                .containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY", "CONFIRM OK");

        transferSagaService.postClearedTransfer(transfer.getId());

        Transfer posted = reload(transfer);
        assertThat(posted.getStatus()).isEqualTo(TransferStatus.POSTED);
        assertThat(posted.getReservationId()).isEqualTo(reservationId);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(1);
        assertThat(fakeLedgerFundsPort.releaseCalls()).isEmpty();
        assertThat(stepsFor(transfer.getId()))
                .containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY", "CONFIRM OK", "POST OK");
        assertThat(eventTypesFor(transfer.getId()))
                .containsExactly("TransferInitiated.v1", "FundsReserved.v1", "TransferBlocked.v1", "TransferPosted.v1");
    }

    @Test
    void theConfirmationIsRecordedAsASenderVerificationStep() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE);

        assertThat(transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .filteredOn(TransferSagaStep.Confirm.Confirmed.class::isInstance)
                .singleElement()
                .isInstanceOf(TransferSagaStep.Confirm.Confirmed.class);
    }

    @Test
    void aConfirmedTransferStillShowsTheDecisionFraudTook() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);
        transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE);

        assertThat(transferRepository.findById(transfer.getId()).orElseThrow().getScreeningDecision())
                .isEqualTo(ScreeningDecision.FLAGGED);
    }

    @Test
    @Tag("M3-S24")
    @DisplayName("A wrong code leaves the transfer blocked and its window unchanged")
    void wrongCodeLeavesTheTransferBlockedAndItsWindowUnchanged() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);
        Instant deadline = confirmationDeadline(transfer.getId());

        assertThatThrownBy(
                        () -> transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), "000000"))
                .isInstanceOf(ConfirmationCodeInvalidException.class)
                .hasMessage("wrong verification code for transfer " + transfer.getId());

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.BLOCKED);
        assertThat(confirmationDeadline(transfer.getId())).isEqualTo(deadline);
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY");
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(fakeLedgerFundsPort.releaseCalls()).isEmpty();
    }

    @Test
    void aRejectedCodeIsLoggedWithTheTransferIdAndNeverTheCodes(CapturedOutput output) {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(
                        transfer.getId(), transfer.getSenderId(), "submitted-guess"))
                .isInstanceOf(ConfirmationCodeInvalidException.class);

        assertThat(output.getOut())
                .contains("WARN")
                .contains("verification code rejected")
                .contains("\"transfer.id\":\"" + transfer.getId() + "\"")
                .doesNotContain("submitted-guess")
                .doesNotContain(VERIFICATION_CODE);
    }

    @ParameterizedTest(name = "\"{0}\" is refused")
    @ValueSource(strings = {"", "test-verification-cod", "test-verification-code ", "TEST-VERIFICATION-CODE"})
    void aCodeThatDiffersInAnyWayFromTheConfiguredOneIsRefused(String code) {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), code))
                .isInstanceOf(ConfirmationCodeInvalidException.class);

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.BLOCKED);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"FAILED_EXPIRED", "BLOCKED_PAST_DEADLINE"})
    @Tag("M3-S25")
    @DisplayName("Confirming after the window closed is refused as expired")
    void confirmingAfterTheWindowClosedIsRefusedAsExpired(String state) {
        Transfer transfer = transferInState(state);

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(
                        transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE))
                .isInstanceOf(ConfirmationExpiredException.class)
                .hasMessage("the confirmation window of transfer " + transfer.getId() + " has closed");

        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"POSTED", "SCREENING", "FAILED_INSUFFICIENT_FUNDS"})
    @Tag("M3-S26")
    @DisplayName("Confirming a transfer not waiting for the sender is refused")
    void confirmingATransferNotWaitingForTheSenderIsRefused(String state) {
        Transfer transfer = transferInState(state);
        TransferStatus before = reload(transfer).getStatus();
        int postsBefore = fakeLedgerFundsPort.postTransferCallCount();

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(
                        transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE))
                .isInstanceOf(TransferNotBlockedException.class)
                .hasMessage("transfer " + transfer.getId() + " is not BLOCKED");

        assertThat(reload(transfer).getStatus()).isEqualTo(before);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(postsBefore);
    }

    @Test
    @Tag("M3-S27")
    @DisplayName("Confirming an unknown transfer is not found")
    void confirmingAnUnknownTransferIsNotFound() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(unknown, UUID.randomUUID(), VERIFICATION_CODE))
                .isInstanceOf(TransferNotFoundException.class)
                .hasMessage("unknown transfer " + unknown);
    }

    @Test
    void anExpiredTransferIsReportedExpiredWhateverTheCode() {
        Transfer transfer = transferInState("BLOCKED_PAST_DEADLINE");

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), "wrong"))
                .isInstanceOf(ConfirmationExpiredException.class);
    }

    @Test
    void aTransferNotBlockedIsReportedNotBlockedWhateverTheCode() {
        Transfer transfer = transferInState("POSTED");

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), "wrong"))
                .isInstanceOf(TransferNotBlockedException.class);
    }

    @Test
    void theRecipientCanReadATransferButNotConfirmIt() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        assertThat(transferSagaService
                        .getTransfer(transfer.getId(), transfer.getRecipientId())
                        .transfer()
                        .getId())
                .isEqualTo(transfer.getId());
        assertThatThrownBy(() -> transferSagaService.confirmTransfer(
                        transfer.getId(), transfer.getRecipientId(), VERIFICATION_CODE))
                .isInstanceOf(TransferNotFoundException.class);
    }

    @Test
    @DisplayName("The sender of a blocked transfer reads its confirmation deadline")
    void theSenderOfABlockedTransferReadsItsConfirmationDeadline() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        assertThat(transferSagaService
                        .getTransfer(transfer.getId(), transfer.getSenderId())
                        .confirmationDeadline())
                .isEqualTo(confirmationDeadline(transfer.getId()));
    }

    @Test
    @DisplayName("The recipient of a blocked transfer reads no confirmation deadline")
    void theRecipientOfABlockedTransferReadsNoConfirmationDeadline() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        assertThat(transferSagaService
                        .getTransfer(transfer.getId(), transfer.getRecipientId())
                        .confirmationDeadline())
                .isNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"POSTED", "FAILED_EXPIRED", "FAILED_INSUFFICIENT_FUNDS", "SCREENING"})
    @DisplayName("The sender of a transfer that is not blocked reads no confirmation deadline")
    void theSenderOfATransferNotBlockedReadsNoConfirmationDeadline(String state) {
        Transfer transfer = transferInState(state);

        assertThat(transferSagaService
                        .getTransfer(transfer.getId(), transfer.getSenderId())
                        .confirmationDeadline())
                .isNull();
    }

    @Test
    @Tag("M3-S48")
    void aThirdPartyIsToldTheTransferDoesNotExist() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);

        assertThatThrownBy(() -> transferSagaService.getTransfer(transfer.getId(), UUID.randomUUID()))
                .isInstanceOf(TransferNotFoundException.class)
                .hasMessage("unknown transfer " + transfer.getId());
    }

    @Test
    void anUnknownTransferIsReportedNotFoundWhateverTheCode() {
        assertThatThrownBy(() -> transferSagaService.confirmTransfer(UUID.randomUUID(), UUID.randomUUID(), "wrong"))
                .isInstanceOf(TransferNotFoundException.class);
    }

    @Test
    void theConfirmationOfABlockedTransferPastItsDeadlineChangesNothing() {
        Transfer transfer = blockedPastItsDeadline();

        boolean confirmed = writer.tryApplyConfirmed(transfer.getId(), Instant.now());

        assertThat(confirmed).isFalse();
        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.BLOCKED);
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "CONFIRM RETRY");
    }

    @Test
    void theConfirmationOfATransferNoLongerBlockedChangesNothing() {
        Transfer transfer = transferInState("POSTED");

        boolean confirmed = writer.tryApplyConfirmed(transfer.getId(), Instant.now());

        assertThat(confirmed).isFalse();
        assertThat(stepsFor(transfer.getId())).containsExactly("RESERVE OK", "SCREEN RETRY", "SCREEN OK", "POST OK");
    }

    @Test
    void aTransferConfirmedTwiceIsPostedOnce() {
        Transfer transfer = blockedTransferWithDeadline(UUID.randomUUID(), 3600);
        transferSagaService.confirmTransfer(transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE);

        assertThatThrownBy(() -> transferSagaService.confirmTransfer(
                        transfer.getId(), transfer.getSenderId(), VERIFICATION_CODE))
                .isInstanceOf(TransferNotBlockedException.class);
        transferSagaService.postClearedTransfer(transfer.getId());

        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(1);
    }

    @TestConfiguration
    static class FakeLedgerFundsPortConfig {
        // @Primary over the real gRPC adapter.
        @Bean
        @Primary
        FakeLedgerFundsPort fakeLedgerFundsPort() {
            return new FakeLedgerFundsPort();
        }
    }
}
