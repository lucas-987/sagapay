package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.application.LogFields;
import dev.treyer.sagapay.orchestrator.application.port.in.AdvanceTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ApplyScreeningResultUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ComputeUnsettledTransferCountByStatusQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.ConfirmTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ExpireOverdueTransfersUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.GetTransferQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.InitiateTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.PostClearedTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ResumeStuckTransfersUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferNotFoundException;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferPageSizeOutOfBoundsException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferFollowUp;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTracingPort;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationCodeInvalidException;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationExpiredException;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.SenderOnlyDetails;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferAmountNotPositiveException;
import dev.treyer.sagapay.orchestrator.domain.TransferCursor;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferIdempotencyKeyReusedException;
import dev.treyer.sagapay.orchestrator.domain.TransferNotBlockedException;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static net.logstash.logback.argument.StructuredArguments.kv;

/** Only {@link #initiateTransfer} is {@code @Transactional}: the other steps
 * call the ledger outside any transaction, then hand their writes to {@link
 * TransferSagaTransitionWriter}, so no database transaction stays open across a network
 * call. */
@Service
public class TransferSagaService
        implements InitiateTransferUseCase,
                AdvanceTransferUseCase,
                ApplyScreeningResultUseCase,
                PostClearedTransferUseCase,
                ResumeStuckTransfersUseCase,
                ExpireOverdueTransfersUseCase,
                ListTransfersQuery,
                GetTransferQuery,
                ConfirmTransferUseCase,
                ComputeUnsettledTransferCountByStatusQuery {

    private static final Logger log = LoggerFactory.getLogger(TransferSagaService.class);

    private record Deadline(
            Supplier<List<Transfer>> overdue, Predicate<Transfer> tryFail, TransferFailureReason failureReason) {}

    private record StuckTransferResumption(Supplier<List<Transfer>> claimBatch, Consumer<Transfer> resume) {}

    /** What the threads of one resumption run share. */
    private static final class ResumptionRun {
        private final AtomicInteger resumedCount = new AtomicInteger();
        private final AtomicReference<LedgerUnavailableException> outage = new AtomicReference<>();
        private final Semaphore ledgerCallPermits;

        private ResumptionRun(int maxParallelLedgerCalls) {
            this.ledgerCallPermits = new Semaphore(maxParallelLedgerCalls);
        }

        private boolean isStopped() {
            return outage.get() != null;
        }
    }

    private final TransferInitiationPort transferInitiation;
    private final TransferLookupPort transferLookup;
    private final TransferBacklogPort transferBacklog;
    private final TransferSagaStepStorePort transferSagaStepStore;
    private final OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;
    private final LedgerFundsPort ledgerFunds;
    private final TransferSagaTransitionWriter transitionWriter;
    private final TransferMetricsPort transferMetrics;
    private final TransferTracingPort transferTracing;
    private final Clock clock;
    private final long resumptionGracePeriodMs;
    private final int overdueBatchSize;
    private final int resumptionClaimSize;
    private final int maxParallelResumptionLedgerCalls;
    private final long resumptionClaimDurationMs;
    private final byte[] verificationCode;

    public TransferSagaService(
            TransferInitiationPort transferInitiation,
            TransferLookupPort transferLookup,
            TransferBacklogPort transferBacklog,
            TransferSagaStepStorePort transferSagaStepStore,
            OutgoingTransferEventPublishingPort outgoingTransferEventPublishing,
            LedgerFundsPort ledgerFunds,
            TransferSagaTransitionWriter transitionWriter,
            TransferMetricsPort transferMetrics,
            TransferTracingPort transferTracing,
            Clock clock,
            TransferSagaSettings settings,
            @Value("${sagapay.fraud.verification-code}") String verificationCode) {
        if (verificationCode.isBlank()) {
            throw new IllegalArgumentException("sagapay.fraud.verification-code must not be blank");
        }
        this.transferInitiation = transferInitiation;
        this.transferLookup = transferLookup;
        this.transferBacklog = transferBacklog;
        this.transferSagaStepStore = transferSagaStepStore;
        this.outgoingTransferEventPublishing = outgoingTransferEventPublishing;
        this.ledgerFunds = ledgerFunds;
        this.transitionWriter = transitionWriter;
        this.transferMetrics = transferMetrics;
        this.transferTracing = transferTracing;
        this.clock = clock;
        this.resumptionGracePeriodMs = settings.resumptionGracePeriodMs();
        this.overdueBatchSize = settings.overdueBatchSize();
        this.resumptionClaimSize = settings.computeResumptionClaimSize();
        this.maxParallelResumptionLedgerCalls = settings.maxParallelResumptionLedgerCalls();
        this.resumptionClaimDurationMs = settings.resumptionClaimDurationMs();
        this.verificationCode = verificationCode.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    @Transactional
    public Result initiateTransfer(
            UUID senderId,
            UUID senderAccountId,
            UUID recipientId,
            UUID recipientAccountId,
            Money amount,
            UUID idempotencyKey,
            String note) {
        if (amount.amount().signum() <= 0) {
            throw new TransferAmountNotPositiveException(amount.amount());
        }
        UUID id = UUID.randomUUID();
        boolean initiated = transferInitiation.tryInitiate(
                id,
                idempotencyKey,
                senderId,
                senderAccountId,
                recipientId,
                recipientAccountId,
                amount.amount(),
                amount.currency().getCurrencyCode(),
                note);

        Transfer transfer = transferInitiation
                .lookupByIdempotencyKey(senderId, idempotencyKey)
                .orElseThrow(() -> new IllegalStateException(
                        "transfer row vanished for sender " + senderId + " / idempotency key " + idempotencyKey));

        if (!initiated && !transfer.isSameRequest(recipientId, amount, note)) {
            log.info(
                    "idempotency key reused for a different transfer",
                    kv(LogFields.TRANSFER_ID, transfer.getId()),
                    kv(LogFields.SENDER_ID, senderId),
                    kv(LogFields.IDEMPOTENCY_KEY, idempotencyKey));
            throw new TransferIdempotencyKeyReusedException(idempotencyKey);
        }

        if (initiated) {
            outgoingTransferEventPublishing.enqueue(
                    new OutgoingTransferEvent.TransferInitiated(transfer, clock.instant()));
            log.info("transfer initiated", kv(LogFields.TRANSFER_ID, transfer.getId()));
        }
        return new Result(transfer, initiated);
    }

    @Override
    public void advanceTransfer(UUID transferId) {
        try {
            reserveFunds(transferId);
        } catch (LedgerUnavailableException e) {
            log.warn(
                    "ledger unavailable, transfer left for the resumption job",
                    kv(LogFields.TRANSFER_ID, transferId),
                    e);
        }
    }

    /** @throws LedgerUnavailableException when the ledger does not answer, so that a batch can stop. */
    private void reserveFunds(UUID transferId) {
        Transfer transfer = requireTransfer(transferId);
        if (transfer.getStatus() != TransferStatus.INITIATED) {
            // The eager path and the resumption job may race on a transfer.
            return;
        }

        TransferReservationResult result;
        try {
            result = ledgerFunds.reserveFunds(
                    transferId.toString(),
                    transfer.getSenderAccountId(),
                    transfer.getRecipientAccountId(),
                    Money.newInstance(transfer.getAmount(), transfer.getCurrency()));
        } catch (LedgerRejectedException e) {
            if (transitionWriter.tryApplyReservationRejected(transferId, transfer, e.getRejection())) {
                transferMetrics.markTransferFailed();
                log.warn(
                        "transfer failed, reservation refused by the ledger",
                        kv(LogFields.TRANSFER_ID, transferId),
                        kv(LogFields.LEDGER_REFUSAL_STATUS, e.getRejection().ledgerStatus()),
                        e);
            }
            return;
        }

        switch (result) {
            case TransferReservationResult.Ok ok -> {
                if (transitionWriter.tryApplyFundsReserved(transferId, transfer, ok.reservationId(), ok.expiresAt())) {
                    log.info("funds reserved, transfer in screening", kv(LogFields.TRANSFER_ID, transferId));
                }
            }
            case TransferReservationResult.InsufficientFunds ignored -> {
                if (transitionWriter.tryApplyInsufficientFunds(transferId, transfer)) {
                    transferMetrics.markTransferFailed();
                    log.info("transfer failed, insufficient funds", kv(LogFields.TRANSFER_ID, transferId));
                }
            }
        }
    }

    @Override
    public void applyScreeningResult(ScreeningResult result) {
        if (result.decision() == ScreeningDecision.FLAGGED) {
            applyFlaggedScreening(result);
            return;
        }
        if (!transitionWriter.tryApplyScreeningCleared(result)) {
            log.info("cleared fraud result skipped", kv(LogFields.TRANSFER_ID, result.transferId()));
            return;
        }
        log.info("transfer cleared by fraud screening", kv(LogFields.TRANSFER_ID, result.transferId()));
        try {
            postTransfer(result.transferId());
        } catch (LedgerUnavailableException e) {
            // CLEARED is durable: the resumption job posts it once the ledger is back.
            log.warn(
                    "ledger unavailable, transfer stays cleared for the resumption job",
                    kv(LogFields.TRANSFER_ID, result.transferId()),
                    e);
        }
    }

    private void applyFlaggedScreening(ScreeningResult result) {
        UUID transferId = result.transferId();
        switch (transitionWriter.applyScreeningFlaggedOrSkip(result)) {
            case BLOCKED -> log.info("transfer blocked on fraud flag", kv(LogFields.TRANSFER_ID, transferId));
            case BLOCKED_SHORTENED -> {
                log.warn("confirmation window shortened to fit the reservation", kv(LogFields.TRANSFER_ID, transferId));
                transferMetrics.markConfirmationWindowShortened();
            }
            case EXPIRED -> {
                transferMetrics.markTransferFailed();
                log.warn(
                        "flagged transfer failed, its reservation leaves no time to confirm",
                        kv(LogFields.TRANSFER_ID, transferId));
                releaseReservationOrLeavePending(transferId);
            }
            case SKIPPED -> log.info("flagged fraud result skipped", kv(LogFields.TRANSFER_ID, transferId));
        }
    }

    private void releaseReservationOrLeavePending(UUID transferId) {
        try {
            releaseReservation(requireTransfer(transferId));
        } catch (LedgerUnavailableException e) {
            log.warn(
                    "ledger unavailable, release left for the resumption job",
                    kv(LogFields.TRANSFER_ID, transferId),
                    e);
        }
    }

    @Override
    public void postClearedTransfer(UUID transferId) {
        try {
            postTransfer(transferId);
        } catch (LedgerUnavailableException e) {
            log.warn(
                    "ledger unavailable, cleared transfer left for the resumption job",
                    kv(LogFields.TRANSFER_ID, transferId),
                    e);
        }
    }

    /** @throws LedgerUnavailableException when the ledger does not answer, so that a batch can stop. */
    private void postTransfer(UUID transferId) {
        Transfer transfer = requireTransfer(transferId);
        if (transfer.getStatus() != TransferStatus.CLEARED) {
            return;
        }

        try {
            ledgerFunds.postTransfer(
                    transferId.toString(),
                    transfer.getSenderAccountId(),
                    transfer.getRecipientAccountId(),
                    Money.newInstance(transfer.getAmount(), transfer.getCurrency()));
        } catch (LedgerRejectedException e) {
            // Typically an expired reservation: the ledger will never post it, and
            // a refused postTransfer moved no money, so FAILED is the outcome.
            if (transitionWriter.tryApplyPostingRejected(transferId, transfer, e.getRejection())) {
                transferMetrics.markTransferFailed();
                log.warn(
                        "transfer failed, post refused by the ledger",
                        kv(LogFields.TRANSFER_ID, transferId),
                        kv(LogFields.LEDGER_REFUSAL_STATUS, e.getRejection().ledgerStatus()),
                        e);
                releaseReservation(transfer);
            }
            return;
        }

        if (transitionWriter.tryApplyPosted(transferId, transfer)) {
            transferMetrics.markTransferPosted();
            log.info("transfer posted", kv(LogFields.TRANSFER_ID, transferId));
        }
    }

    @Override
    public int resumeStuckTransfers() {
        // Fixed for the whole run: the transfers that become stuck meanwhile wait for the next one,
        // so that a run under load still ends.
        Instant cutoff = clock.instant().minusMillis(resumptionGracePeriodMs);
        List<StuckTransferResumption> resumptions = List.of(
                new StuckTransferResumption(
                        () -> transferBacklog.markStuckInitiatedTransfersForResumption(
                                cutoff, resumptionClaimDurationMs, resumptionClaimSize),
                        transfer -> reserveFunds(transfer.getId())),
                new StuckTransferResumption(
                        () -> transferBacklog.markStuckClearedTransfersForResumption(
                                cutoff, resumptionClaimDurationMs, resumptionClaimSize),
                        transfer -> postTransfer(transfer.getId())),
                new StuckTransferResumption(
                        () -> transferBacklog.markFailedTransfersWithPendingReleaseForResumption(
                                cutoff, resumptionClaimDurationMs, resumptionClaimSize),
                        this::releaseReservation));
        ResumptionRun run = new ResumptionRun(maxParallelResumptionLedgerCalls);
        try (ExecutorService ledgerCallers = Executors.newVirtualThreadPerTaskExecutor()) {
            boolean isBacklogLeft;
            do {
                isBacklogLeft = false;
                for (StuckTransferResumption resumption : resumptions) {
                    if (!run.isStopped()) {
                        isBacklogLeft |= tryResumeBatch(resumption, ledgerCallers, run);
                    }
                }
            } while (isBacklogLeft && !run.isStopped());
        }
        if (run.isStopped()) {
            // The remaining transfers need the same ledger: retry them at the next run.
            log.warn(
                    "ledger unavailable, resumption run stopped early",
                    kv(LogFields.RESUMED_TRANSFER_COUNT, run.resumedCount.get()),
                    run.outage.get());
        }
        return run.resumedCount.get();
    }

    /**
     * Resumes one claimed batch and ends its claims, except those of the transfers that failed: they
     * are retried once their claim expires, and stay out of the way of the others until then.
     *
     * @return whether more of this kind may be waiting: the batch was full and not all of it failed.
     */
    private boolean tryResumeBatch(
            StuckTransferResumption resumption, ExecutorService ledgerCallers, ResumptionRun run) {
        List<Transfer> batch = resumption.claimBatch().get();
        if (batch.isEmpty()) {
            return false;
        }
        Set<UUID> failed = ConcurrentHashMap.newKeySet();
        CompletableFuture.allOf(batch.stream()
                        .map(transfer -> {
                            // Taken before the thread starts, to keep the order of the batch.
                            run.ledgerCallPermits.acquireUninterruptibly();
                            return CompletableFuture.runAsync(
                                            () -> resumeUnlessStopped(transfer, resumption.resume(), run, failed),
                                            ledgerCallers)
                                    .whenComplete((done, failure) -> run.ledgerCallPermits.release());
                        })
                        .toArray(CompletableFuture[]::new))
                .join();
        transferBacklog.markResumptionsEnded(batch.stream()
                .map(Transfer::getId)
                .filter(id -> !failed.contains(id))
                .toList());
        return batch.size() == resumptionClaimSize && failed.size() < batch.size();
    }

    private void resumeUnlessStopped(
            Transfer transfer, Consumer<Transfer> resume, ResumptionRun run, Set<UUID> failed) {
        if (run.isStopped()) {
            return;
        }
        try {
            if (tryResumeLoggingFailure(transfer, resume)) {
                run.resumedCount.incrementAndGet();
            } else {
                failed.add(transfer.getId());
            }
        } catch (LedgerUnavailableException e) {
            run.outage.compareAndSet(null, e);
        }
    }

    /**
     * Whether the retry succeeded. The failure is logged inside the trace, where the operator coming
     * from the transfer's logs finds it; one bad transfer must not keep the others stuck, so only an
     * unavailable ledger leaves this method.
     */
    private boolean tryResumeLoggingFailure(Transfer transfer, Consumer<Transfer> resume) {
        try {
            transferTracing.runInOwnTrace(TransferFollowUp.RESUMPTION, transfer.getId(), () -> {
                try {
                    resume.accept(transfer);
                } catch (LedgerUnavailableException e) {
                    throw e;
                } catch (RuntimeException e) {
                    log.error("stuck transfer could not be resumed", kv(LogFields.TRANSFER_ID, transfer.getId()), e);
                    throw e;
                }
            });
            return true;
        } catch (LedgerUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public int expireOverdueTransfers() {
        Instant now = clock.instant();
        List<Deadline> deadlines = List.of(
                new Deadline(
                        () -> transferBacklog.listTransfersWithOverdueScreening(now, overdueBatchSize),
                        transfer -> transitionWriter.tryApplyScreeningTimedOut(transfer.getId(), transfer),
                        TransferFailureReason.SCREENING_TIMEOUT),
                new Deadline(
                        () -> transferBacklog.listTransfersWithOverdueConfirmation(now, overdueBatchSize),
                        transfer -> transitionWriter.tryApplyConfirmationExpired(transfer.getId(), transfer),
                        TransferFailureReason.VERIFICATION_EXPIRED));
        AtomicInteger failedCount = new AtomicInteger();
        try {
            for (Deadline deadline : deadlines) {
                for (Transfer transfer : deadline.overdue().get()) {
                    expireLoggingFailure(transfer, deadline, failedCount);
                }
            }
        } catch (LedgerUnavailableException e) {
            // The pending release is left to the resumption job; the remaining transfers
            // need the same ledger and stay overdue for the next run.
            log.warn(
                    "ledger unavailable, expiry run stopped early",
                    kv(LogFields.FAILED_TRANSFER_COUNT, failedCount.get()),
                    e);
        }
        return failedCount.get();
    }

    /**
     * Fails one overdue transfer and releases its reservation, in a trace of its own, and counts it
     * once it is failed, even when its release then fails. The failure is logged inside the trace;
     * one bad transfer must not keep the others' reservations held, so only an unavailable ledger
     * leaves this method.
     */
    private void expireLoggingFailure(Transfer transfer, Deadline deadline, AtomicInteger failedCount) {
        try {
            transferTracing.runInOwnTrace(TransferFollowUp.EXPIRY, transfer.getId(), () -> {
                try {
                    if (!deadline.tryFail().test(transfer)) {
                        return;
                    }
                    failedCount.incrementAndGet();
                    transferMetrics.markTransferFailed();
                    log.info(
                            "overdue transfer failed",
                            kv(LogFields.TRANSFER_ID, transfer.getId()),
                            kv(LogFields.TRANSFER_FAILURE_REASON, deadline.failureReason()));
                    releaseReservation(transfer);
                } catch (LedgerUnavailableException e) {
                    throw e;
                } catch (RuntimeException e) {
                    log.error("overdue transfer could not be ended", kv(LogFields.TRANSFER_ID, transfer.getId()), e);
                    throw e;
                }
            });
        } catch (LedgerUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            // Logged in the transfer's trace; the next transfers are expired all the same.
        }
    }

    /** A refusal ends the step; an unavailability propagates and leaves it
     * pending for the resumption job. */
    private void releaseReservation(Transfer transfer) {
        UUID transferId = transfer.getId();
        try {
            ledgerFunds.releaseReservation(transferId.toString(), transfer.getReservationId());
        } catch (LedgerRejectedException e) {
            transitionWriter.markReservationReleaseRefused(transferId, e.getRejection());
            // Not retried: the money stays held until the reservation expires.
            log.error(
                    "reservation release refused by the ledger",
                    kv(LogFields.TRANSFER_ID, transferId),
                    kv(LogFields.LEDGER_REFUSAL_STATUS, e.getRejection().ledgerStatus()),
                    e);
            return;
        }
        transitionWriter.markReservationReleased(transferId);
        log.info("reservation released", kv(LogFields.TRANSFER_ID, transferId));
    }

    @Override
    public Map<TransferStatus, Long> computeUnsettledTransferCountByStatus() {
        return transferBacklog.computeUnsettledTransferCountByStatus();
    }

    @Override
    public Page listTransfers(
            UUID userId, Direction direction, TransferStatus status, TransferCursor after, int limit) {
        if (limit < 1 || limit > LIST_TRANSFERS_MAX_LIMIT) {
            throw new TransferPageSizeOutOfBoundsException(limit, LIST_TRANSFERS_MAX_LIMIT);
        }
        boolean includeSent = direction != Direction.RECEIVED;
        boolean includeReceived = direction != Direction.SENT;
        Instant afterCreatedAt = after == null ? null : after.createdAt();
        UUID afterId = after == null ? null : after.id();

        // limit + 1: the extra row only signals a next page.
        List<Transfer> rows = transferLookup.listPageForUser(
                userId, includeSent, includeReceived, status, afterCreatedAt, afterId, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<Transfer> items = hasMore ? rows.subList(0, limit) : rows;
        TransferCursor next = hasMore ? TransferCursor.fromTransfer(items.get(items.size() - 1)) : null;
        return new Page(items, next);
    }

    @Override
    public TransferWithSteps getTransfer(UUID transferId, UUID userId) {
        Transfer transfer = transferLookup
                .find(transferId)
                .filter(found -> userId.equals(found.getSenderId()) || userId.equals(found.getRecipientId()))
                .orElseThrow(() -> new TransferNotFoundException(transferId));
        List<TransferSagaStep> steps = transferSagaStepStore.listStepsOfTransfer(transferId);
        return new TransferWithSteps(
                transfer,
                SenderOnlyDetails.isVisibleTo(transfer.getSenderId(), userId) ? steps : List.of(),
                findConfirmationDeadlineVisibleTo(transfer, steps, userId).orElse(null));
    }

    /** Only the sender of a blocked transfer is shown its deadline. */
    private static Optional<Instant> findConfirmationDeadlineVisibleTo(
            Transfer transfer, List<TransferSagaStep> steps, UUID userId) {
        if (transfer.getStatus() != TransferStatus.BLOCKED
                || !transfer.getSenderId().equals(userId)) {
            return Optional.empty();
        }
        return Optional.of(getOpenedConfirmation(transfer, steps).deadline());
    }

    @Override
    public Transfer confirmTransfer(UUID transferId, UUID senderId, String code) {
        Transfer transfer = transferLookup
                .find(transferId)
                .filter(found -> senderId.equals(found.getSenderId()))
                .orElseThrow(() -> new TransferNotFoundException(transferId));
        if (isConfirmationExpired(transfer)) {
            throw new ConfirmationExpiredException(transferId);
        }
        if (transfer.getStatus() != TransferStatus.BLOCKED) {
            throw new TransferNotBlockedException(transferId);
        }
        if (!MessageDigest.isEqual(code.getBytes(StandardCharsets.UTF_8), verificationCode)) {
            log.warn("verification code rejected", kv(LogFields.TRANSFER_ID, transferId));
            throw new ConfirmationCodeInvalidException(transferId);
        }
        if (!transitionWriter.tryApplyConfirmed(transferId, clock.instant())) {
            throw getRefusalOfLostConfirmation(transferId);
        }
        log.info("transfer confirmed by sender", kv(LogFields.TRANSFER_ID, transferId));
        return requireTransfer(transferId);
    }

    // The compare-and-set found no BLOCKED transfer inside its window: the expiry job or another
    // confirmation won. Still BLOCKED means the deadline passed after the read.
    private RuntimeException getRefusalOfLostConfirmation(UUID transferId) {
        Transfer current = requireTransfer(transferId);
        if (current.hasFailedForExpiredConfirmation() || current.getStatus() == TransferStatus.BLOCKED) {
            return new ConfirmationExpiredException(transferId);
        }
        return new TransferNotBlockedException(transferId);
    }

    private boolean isConfirmationExpired(Transfer transfer) {
        if (transfer.hasFailedForExpiredConfirmation()) {
            return true;
        }
        if (transfer.getStatus() != TransferStatus.BLOCKED) {
            return false;
        }
        return getOpenedConfirmation(transfer, transferSagaStepStore.listStepsOfTransfer(transfer.getId()))
                .isPastDeadline(clock.instant());
    }

    private static TransferSagaStep.Confirm.Opened getOpenedConfirmation(
            Transfer transfer, List<TransferSagaStep> steps) {
        return TransferSagaStep.findOpenedConfirmation(steps)
                .orElseThrow(() -> new IllegalStateException(
                        "blocked transfer " + transfer.getId() + " has no open confirmation window"));
    }

    private Transfer requireTransfer(UUID transferId) {
        return transferLookup.find(transferId).orElseThrow(() -> new TransferNotFoundException(transferId));
    }
}
