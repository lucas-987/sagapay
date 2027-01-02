package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferJpaRepository extends JpaRepository<Transfer, UUID> {

    // The rows are picked in a materialized query of their own: as a subquery of the update, a plan
    // could run it again for each row and claim more than the limit.
    String CLAIM_TRANSFERS_SQL_PREFIX = "with picked as materialized (select id from transfers where ";

    String CLAIM_TRANSFERS_SQL_SUFFIX = "and updated_at < :cutoff "
            + "and (resumption_claimed_until is null or resumption_claimed_until < now()) "
            + "order by updated_at, id limit :limit for update skip locked), "
            + "claimed as (update transfers set resumption_claimed_until = "
            + "now() + :claimDurationMs * interval '1 millisecond' from picked "
            + "where transfers.id = picked.id returning transfers.*) "
            + "select * from claimed order by updated_at, id";

    Optional<Transfer> findBySenderIdAndIdempotencyKey(UUID senderId, UUID idempotencyKey);

    /**
     * Claims the oldest transfers that match and that no other instance holds, and returns them. The
     * claim lasts by the database's clock, the one every instance shares; {@code SKIP LOCKED} lets two
     * claims made at once take different rows instead of waiting for each other. The status is a
     * literal because Postgres matches the partial index {@code idx_transfers_in_flight} only to a
     * condition whose values it knows while planning. {@code updatedAt} tells how long a transfer has
     * been in its status, so a claim leaves it alone.
     */
    @Transactional
    @Query(
            nativeQuery = true,
            value = CLAIM_TRANSFERS_SQL_PREFIX + "status = 'INITIATED' " + CLAIM_TRANSFERS_SQL_SUFFIX)
    List<Transfer> claimStuckInitiated(
            @Param("cutoff") Instant cutoff, @Param("claimDurationMs") long claimDurationMs, @Param("limit") int limit);

    @Transactional
    @Query(nativeQuery = true, value = CLAIM_TRANSFERS_SQL_PREFIX + "status = 'CLEARED' " + CLAIM_TRANSFERS_SQL_SUFFIX)
    List<Transfer> claimStuckCleared(
            @Param("cutoff") Instant cutoff, @Param("claimDurationMs") long claimDurationMs, @Param("limit") int limit);

    /** The condition is the predicate of the partial index {@code idx_transfers_release_pending}. */
    @Transactional
    @Query(nativeQuery = true, value = CLAIM_TRANSFERS_SQL_PREFIX + "release_pending " + CLAIM_TRANSFERS_SQL_SUFFIX)
    List<Transfer> claimFailedWithPendingRelease(
            @Param("cutoff") Instant cutoff, @Param("claimDurationMs") long claimDurationMs, @Param("limit") int limit);

    @Transactional
    @Modifying
    @Query(nativeQuery = true, value = "update transfers set resumption_claimed_until = null where id in (:ids)")
    void endResumptionClaims(@Param("ids") Collection<UUID> ids);

    /** The casts type the optional filters: a parameter used only in
     * {@code ? is null} gives Postgres no type. */
    @Query("select t from Transfer t where "
            + "((:includeSent = true and t.senderId = :userId) or (:includeReceived = true and t.recipientId = :userId)) "
            + "and (cast(:status as string) is null or t.status = :status) "
            + "and (cast(:afterCreatedAt as timestamp) is null or t.createdAt < :afterCreatedAt "
            + "     or (t.createdAt = :afterCreatedAt and t.id < :afterId)) "
            + "order by t.createdAt desc, t.id desc")
    List<Transfer> findPageForUser(
            @Param("userId") UUID userId,
            @Param("includeSent") boolean includeSent,
            @Param("includeReceived") boolean includeReceived,
            @Param("status") TransferStatus status,
            @Param("afterCreatedAt") Instant afterCreatedAt,
            @Param("afterId") UUID afterId,
            Pageable pageable);

    /** One row per status that has transfers. The statuses are the ones of the partial index of the
     * transfers still in flight, so the count reads that index and not the table, which keeps growing
     * with the settled transfers. They are literals because Postgres matches a partial index only to a
     * condition whose values it knows while planning: bound as a parameter, they lose the index under a
     * generic plan. */
    @Query("select t.status as status, count(t) as total from Transfer t "
            + "where t.status in ('INITIATED', 'SCREENING', 'BLOCKED', 'CLEARED') group by t.status")
    List<StatusCount> computeUnsettledCountByStatus();

    interface StatusCount {
        TransferStatus getStatus();

        long getTotal();
    }

    /** The deadline is the one of the transfer's open wait of the given step: at most one, since a
     * transfer waits once for each kind of answer. Oldest deadline first, then by id, so the order
     * is the same on every call. */
    @Query(nativeQuery = true, value = """
            select t.* from transfers t
            join saga_steps d on d.transfer_id = t.id and d.step = :step and d.outcome = :openOutcome
            where t.status = :status
              and d.deadline < :now
            order by d.deadline, t.id
            limit :limit
            """)
    List<Transfer> findOverdue(
            @Param("status") String status,
            @Param("now") Instant now,
            @Param("limit") int limit,
            @Param("step") String step,
            @Param("openOutcome") String openOutcome);

    /** @return 0 when a replay already created the transfer. Unlike a caught
     * constraint violation, {@code ON CONFLICT DO NOTHING} leaves the transaction
     * usable for the read-back. */
    @Modifying
    @Query(nativeQuery = true, value = """
            insert into transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id,
                recipient_account_id, amount, currency, note, status, created_at, updated_at)
            values (:id, :idempotencyKey, :senderId, :senderAccountId, :recipientId, :recipientAccountId,
                :amount, :currency, :note, 'INITIATED', now(), now())
            on conflict (sender_id, idempotency_key) do nothing
            """)
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("idempotencyKey") UUID idempotencyKey,
            @Param("senderId") UUID senderId,
            @Param("senderAccountId") UUID senderAccountId,
            @Param("recipientId") UUID recipientId,
            @Param("recipientAccountId") UUID recipientAccountId,
            @Param("amount") BigDecimal amount,
            @Param("currency") String currency,
            @Param("note") String note);

    @Modifying
    @Query("update Transfer t set t.status = :toStatus, t.reservationId = :reservationId, "
            + "t.reservationExpiresAt = :reservationExpiresAt, t.updatedAt = CURRENT_TIMESTAMP "
            + "where t.id = :id and t.status = :fromStatus")
    int transitionWithReservation(
            @Param("id") UUID id,
            @Param("fromStatus") TransferStatus fromStatus,
            @Param("toStatus") TransferStatus toStatus,
            @Param("reservationId") UUID reservationId,
            @Param("reservationExpiresAt") Instant reservationExpiresAt);

    @Modifying
    @Query("update Transfer t set t.status = :toStatus, t.updatedAt = CURRENT_TIMESTAMP "
            + "where t.id = :id and t.status = :fromStatus")
    int transitionStatus(
            @Param("id") UUID id,
            @Param("fromStatus") TransferStatus fromStatus,
            @Param("toStatus") TransferStatus toStatus);

    /** While a transfer is in screening, its only open SCREEN step is the screening deadline. */
    String BEFORE_SCREENING_DEADLINE = "t.status = 'SCREENING' and not exists (select 1 from TransferSagaStepEntity s "
            + "where s.transferId = t.id and s.step = 'SCREEN' and s.outcome = 'RETRY' and s.deadline < :now)";

    @Modifying
    @Query(
            "update Transfer t set t.status = 'CLEARED', t.screeningDecision = 'CLEARED', t.screeningScore = :screeningScore, "
                    + "t.screeningReasons = :screeningReasons, t.updatedAt = CURRENT_TIMESTAMP where t.id = :id and "
                    + BEFORE_SCREENING_DEADLINE)
    int transitionToCleared(
            @Param("id") UUID id,
            @Param("screeningScore") BigDecimal screeningScore,
            @Param("screeningReasons") List<String> screeningReasons,
            @Param("now") Instant now);

    @Modifying
    @Query(
            "update Transfer t set t.status = 'BLOCKED', t.screeningDecision = 'FLAGGED', t.screeningScore = :screeningScore, "
                    + "t.screeningReasons = :screeningReasons, t.updatedAt = CURRENT_TIMESTAMP where t.id = :id and "
                    + BEFORE_SCREENING_DEADLINE)
    int transitionToBlocked(
            @Param("id") UUID id,
            @Param("screeningScore") BigDecimal screeningScore,
            @Param("screeningReasons") List<String> screeningReasons,
            @Param("now") Instant now);

    @Modifying
    @Query("update Transfer t set t.status = 'FAILED', t.failureReason = 'VERIFICATION_EXPIRED', "
            + "t.screeningDecision = 'FLAGGED', t.screeningScore = :screeningScore, t.screeningReasons = :screeningReasons, "
            + "t.updatedAt = CURRENT_TIMESTAMP where t.id = :id and " + BEFORE_SCREENING_DEADLINE)
    int transitionFlaggedToExpired(
            @Param("id") UUID id,
            @Param("screeningScore") BigDecimal screeningScore,
            @Param("screeningReasons") List<String> screeningReasons,
            @Param("now") Instant now);

    @Modifying
    @Query(
            "update Transfer t set t.status = :toStatus, t.failureReason = :failureReason, t.updatedAt = CURRENT_TIMESTAMP "
                    + "where t.id = :id and t.status = :fromStatus")
    int transitionToFailed(
            @Param("id") UUID id,
            @Param("fromStatus") TransferStatus fromStatus,
            @Param("toStatus") TransferStatus toStatus,
            @Param("failureReason") TransferFailureReason failureReason);

    /** The open CONFIRM step holds the confirmation deadline. Clearing the persistence
     * context makes the next read of the transfer see the new status, also inside an
     * open-session-in-view request that already loaded it. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            update transfers t set status = 'CLEARED', updated_at = now()
            where t.id = :id and t.status = 'BLOCKED'
              and (select s.deadline from saga_steps s
                   where s.transfer_id = t.id and s.step = :step and s.outcome = :openOutcome) >= :now
            """)
    int transitionBlockedToCleared(
            @Param("id") UUID id,
            @Param("now") Instant now,
            @Param("step") String step,
            @Param("openOutcome") String openOutcome);

    // Not a transition: updatedAt stays the moment the transfer entered its status.
    @Modifying
    @Query("update Transfer t set t.releasePending = :pending where t.id = :id")
    int setReleasePending(@Param("id") UUID id, @Param("pending") boolean pending);
}
