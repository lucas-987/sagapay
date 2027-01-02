package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class TransferJpaRepositoryTest {

    @Autowired
    private TransferJpaRepository transfers;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TestEntityManager entityManager;

    private void insertRaw(UUID id, UUID senderId, UUID idempotencyKey) {
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                idempotencyKey,
                senderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("10.0000"),
                "EUR");
    }

    // Raw SQL, to test the database constraint itself.
    @Test
    void uniqueSenderIdAndIdempotencyKeyIsEnforcedAtTheDatabaseLevel() {
        UUID senderId = UUID.randomUUID();
        UUID idempotencyKey = UUID.randomUUID();
        insertRaw(UUID.randomUUID(), senderId, idempotencyKey);

        assertThatThrownBy(() -> insertRaw(UUID.randomUUID(), senderId, idempotencyKey))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aDifferentSenderCanReuseTheSameIdempotencyKey() {
        UUID idempotencyKey = UUID.randomUUID();
        insertRaw(UUID.randomUUID(), UUID.randomUUID(), idempotencyKey);

        // The constraint is on the pair.
        insertRaw(UUID.randomUUID(), UUID.randomUUID(), idempotencyKey);
    }

    @Test
    void saveAndFindByIdRoundTripsAllFieldsIncludingTheNativeEnumStatusColumn() {
        UUID senderId = UUID.randomUUID();
        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                senderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("80.0000"),
                "EUR",
                "pizza",
                Instant.now());

        Transfer saved = transfers.saveAndFlush(transfer);
        entityManager.clear();
        Transfer found = transfers.findById(saved.getId()).orElseThrow();

        assertThat(found.getStatus()).isEqualTo(TransferStatus.INITIATED);
        assertThat(found.getSenderId()).isEqualTo(senderId);
        assertThat(found.getAmount()).isEqualByComparingTo("80.0000");
        assertThat(found.getNote()).isEqualTo("pizza");
    }

    @Test
    void findBySenderIdAndIdempotencyKeyFindsTheExistingTransfer() {
        UUID senderId = UUID.randomUUID();
        UUID idempotencyKey = UUID.randomUUID();
        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                idempotencyKey,
                senderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("5.0000"),
                "EUR",
                null,
                Instant.now());
        transfers.saveAndFlush(transfer);

        assertThat(transfers.findBySenderIdAndIdempotencyKey(senderId, idempotencyKey))
                .isPresent();
        assertThat(transfers.findBySenderIdAndIdempotencyKey(senderId, UUID.randomUUID()))
                .isEmpty();
    }

    private Transfer newTransfer() {
        return transfers.saveAndFlush(new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("5.0000"),
                "EUR",
                null,
                Instant.now()));
    }

    @ParameterizedTest
    @EnumSource(TransferStatus.class)
    void everyStatusRoundTripsThroughTheNativeEnumColumn(TransferStatus status) {
        Transfer saved = newTransfer();
        jdbcTemplate.update("update transfers set status = ? where id = ?", status.name(), saved.getId());
        entityManager.clear();

        assertThat(transfers.findById(saved.getId()).orElseThrow().getStatus()).isEqualTo(status);
    }

    @Test
    void fraudScoreAndReasonsRoundTrip() {
        Transfer saved = newTransfer();
        jdbcTemplate.update(
                "update transfers set fraud_score = ?, fraud_reasons = ?::text[] where id = ?",
                new BigDecimal("0.8765"),
                "{HIGH_AMOUNT,NEW_RECIPIENT}",
                saved.getId());
        entityManager.clear();

        Transfer found = transfers.findById(saved.getId()).orElseThrow();

        assertThat(found.getScreeningScore()).isEqualByComparingTo("0.8765");
        assertThat(found.getScreeningReasons()).containsExactly("HIGH_AMOUNT", "NEW_RECIPIENT");
    }

    @Test
    void fraudScoreAndReasonsAreAbsentByDefault() {
        Transfer saved = newTransfer();
        entityManager.clear();

        Transfer found = transfers.findById(saved.getId()).orElseThrow();

        assertThat(found.getScreeningScore()).isNull();
        assertThat(found.getScreeningReasons()).isNull();
    }

    private UUID transferWith(TransferStatus status, Instant updatedAt, String... releaseOutcomes) {
        UUID id = newTransfer().getId();
        jdbcTemplate.update(
                "update transfers set status = ?, updated_at = ? where id = ?",
                status.name(),
                java.sql.Timestamp.from(updatedAt),
                id);
        for (String outcome : releaseOutcomes) {
            jdbcTemplate.update(
                    "insert into saga_steps (transfer_id, step, outcome) values (?, 'RELEASE', ?)", id, outcome);
        }
        entityManager.clear();
        return id;
    }

    @Test
    void claimFailedWithPendingReleaseReturnsTheOldestFlaggedTransfersUpToTheLimit() {
        Instant now = Instant.now();
        Instant cutoff = now.minus(1, ChronoUnit.MINUTES);
        UUID older = pendingRelease(now.minus(2, ChronoUnit.HOURS));
        UUID newer = pendingRelease(now.minus(1, ChronoUnit.HOURS));
        pendingRelease(now.minus(30, ChronoUnit.MINUTES));
        pendingRelease(now);
        transferWith(TransferStatus.FAILED, now.minus(3, ChronoUnit.HOURS));

        List<Transfer> found = transfers.claimFailedWithPendingRelease(cutoff, 60_000, 2);

        assertThat(found).extracting(Transfer::getId).containsExactly(older, newer);
    }

    private UUID pendingRelease(Instant updatedAt) {
        UUID id = transferWith(TransferStatus.FAILED, updatedAt);
        jdbcTemplate.update("update transfers set release_pending = true where id = ?", id);
        return id;
    }

    @Test
    void aClaimLastsItsDurationFromTheClockOfTheDatabase() {
        UUID stuck = transferWith(TransferStatus.CLEARED, Instant.now().minus(1, ChronoUnit.HOURS));

        transfers.claimStuckCleared(Instant.now(), 90_500, 1);

        // now() is the start of the test's transaction, for the claim and for this query alike.
        assertThat(jdbcTemplate.queryForObject(
                        "select cast(resumption_claimed_until - now() as text) from transfers where id = ?",
                        String.class,
                        stuck))
                .isEqualTo("00:01:30.5");
    }

    @Test
    void claimStuckClearedTakesTheLongestWaitingFirstUpToTheLimit() {
        Instant now = Instant.now();
        UUID older = transferWith(TransferStatus.CLEARED, now.minus(3, ChronoUnit.HOURS));
        UUID newer = transferWith(TransferStatus.CLEARED, now.minus(2, ChronoUnit.HOURS));
        transferWith(TransferStatus.CLEARED, now.minus(1, ChronoUnit.HOURS));
        transferWith(TransferStatus.POSTED, now.minus(4, ChronoUnit.HOURS));

        List<Transfer> found = transfers.claimStuckCleared(now.minus(1, ChronoUnit.MINUTES), 60_000, 2);

        assertThat(found).extracting(Transfer::getId).containsExactly(older, newer);
    }

    @Test
    void claimStuckClearedLeavesOutATransferUpdatedAfterTheCutoff() {
        Instant now = Instant.now();
        UUID stuck = transferWith(TransferStatus.CLEARED, now.minus(1, ChronoUnit.HOURS));
        transferWith(TransferStatus.CLEARED, now);

        List<Transfer> found = transfers.claimStuckCleared(now.minus(1, ChronoUnit.MINUTES), 60_000, 2);

        assertThat(found).extracting(Transfer::getId).containsExactly(stuck);
    }

    @Test
    void aResultAfterTheScreeningDeadlineMovesNothingBeforeTheExpiryJobRuns() {
        Instant now = Instant.now();
        UUID late = transferWithScreenDeadlines(TransferStatus.SCREENING, now.minusSeconds(1));
        BigDecimal score = new BigDecimal("0.1000");

        assertThat(transfers.transitionToCleared(late, score, List.of(), now)).isZero();
        assertThat(transfers.transitionToBlocked(late, score, List.of(), now)).isZero();
        assertThat(transfers.transitionFlaggedToExpired(late, score, List.of(), now))
                .isZero();
    }

    @Test
    void aResultAtTheScreeningDeadlineIsStillInTime() {
        Instant now = Instant.now();
        UUID cleared = transferWithScreenDeadlines(TransferStatus.SCREENING, now);
        UUID blocked = transferWithScreenDeadlines(TransferStatus.SCREENING, now);
        BigDecimal score = new BigDecimal("0.1000");

        assertThat(transfers.transitionToCleared(cleared, score, List.of(), now))
                .isEqualTo(1);
        assertThat(transfers.transitionToBlocked(blocked, score, List.of(), now))
                .isEqualTo(1);
    }

    private UUID transferWithScreenDeadlines(TransferStatus status, Instant... screenRetryDeadlines) {
        UUID id = transferWith(status, Instant.now());
        for (Instant deadline : screenRetryDeadlines) {
            insertOpenWait(id, "SCREEN", deadline);
        }
        return id;
    }

    private UUID blockedTransfer(Instant screeningDeadline, Instant confirmationDeadline) {
        UUID id = transferWith(TransferStatus.BLOCKED, Instant.now());
        insertOpenWait(id, "SCREEN", screeningDeadline);
        insertOpenWait(id, "CONFIRM", confirmationDeadline);
        return id;
    }

    private UUID transferWithConfirmationDeadlines(TransferStatus status, Instant... confirmRetryDeadlines) {
        UUID id = transferWith(status, Instant.now());
        for (Instant deadline : confirmRetryDeadlines) {
            insertOpenWait(id, "CONFIRM", deadline);
        }
        return id;
    }

    private void insertOpenWait(UUID transferId, String step, Instant deadline) {
        jdbcTemplate.update(
                "insert into saga_steps (transfer_id, step, outcome, deadline) values (?, ?, 'RETRY', ?)",
                transferId,
                step,
                java.sql.Timestamp.from(deadline));
    }

    @Test
    void findOverdueReturnsExactlyTheTransfersInThatStatusWhoseScreeningDeadlineIsPast() {
        Instant now = Instant.now();
        Instant past = now.minus(5, ChronoUnit.SECONDS);
        Instant future = now.plus(5, ChronoUnit.SECONDS);
        UUID screeningOverdue = transferWithScreenDeadlines(TransferStatus.SCREENING, past);
        transferWithScreenDeadlines(TransferStatus.SCREENING, future);
        transferWithScreenDeadlines(TransferStatus.SCREENING);
        blockedTransfer(past, past);
        transferWithScreenDeadlines(TransferStatus.CLEARED, past);
        blockedTransfer(past, future);

        List<Transfer> found = transfers.findOverdue(TransferStatus.SCREENING.name(), now, 10, "SCREEN", "RETRY");

        assertThat(found).extracting(Transfer::getId).containsExactly(screeningOverdue);
    }

    @Test
    void findOverdueReturnsABlockedTransferWhoseConfirmationWindowIsPast() {
        Instant now = Instant.now();
        Instant past = now.minus(5, ChronoUnit.SECONDS);
        UUID blockedOverdue = blockedTransfer(now.plus(1, ChronoUnit.HOURS), past);
        transferWithScreenDeadlines(TransferStatus.SCREENING, past);
        blockedTransfer(past, now.plus(1, ChronoUnit.HOURS));

        List<Transfer> found = transfers.findOverdue(TransferStatus.BLOCKED.name(), now, 10, "CONFIRM", "RETRY");

        assertThat(found).extracting(Transfer::getId).containsExactly(blockedOverdue);
    }

    @Test
    void findOverdueFindsAConfirmationPastItsDeadlineWhenALaterScreenRowExists() {
        Instant now = Instant.now();
        UUID id = blockedTransfer(now.plus(1, ChronoUnit.HOURS), now.minus(5, ChronoUnit.SECONDS));
        jdbcTemplate.update("insert into saga_steps (transfer_id, step, outcome) values (?, 'SCREEN', 'OK')", id);

        List<Transfer> found = transfers.findOverdue(TransferStatus.BLOCKED.name(), now, 10, "CONFIRM", "RETRY");

        assertThat(found).extracting(Transfer::getId).containsExactly(id);
    }

    @ParameterizedTest
    @CsvSource({"-1, true", "0, false", "1, false"})
    void findOverdueIsStrictlyBeforeNow(long deadlineOffsetMillis, boolean returned) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        UUID id = transferWithScreenDeadlines(TransferStatus.SCREENING, now.plusMillis(deadlineOffsetMillis));

        List<Transfer> found = transfers.findOverdue(TransferStatus.SCREENING.name(), now, 10, "SCREEN", "RETRY");

        assertThat(found).extracting(Transfer::getId).isEqualTo(returned ? List.of(id) : List.of());
    }

    @Test
    void findOverdueReturnsTheOldestDeadlinesFirstThenByIdAndStopsAtTheLimit() {
        Instant now = Instant.now();
        Instant older = now.minus(10, ChronoUnit.SECONDS);
        Instant newer = now.minus(5, ChronoUnit.SECONDS);
        UUID newest = transferWithScreenDeadlines(TransferStatus.SCREENING, newer);
        UUID oldest = transferWithScreenDeadlines(TransferStatus.SCREENING, older);
        UUID tieA = transferWithScreenDeadlines(TransferStatus.SCREENING, newer);
        List<UUID> tied = Stream.of(newest, tieA)
                .sorted(java.util.Comparator.comparing(UUID::toString))
                .toList();

        List<Transfer> found = transfers.findOverdue(TransferStatus.SCREENING.name(), now, 2, "SCREEN", "RETRY");

        assertThat(found).extracting(Transfer::getId).containsExactly(oldest, tied.get(0));
    }

    private TransferStatus statusOf(UUID id) {
        return TransferStatus.valueOf(
                jdbcTemplate.queryForObject("select status::text from transfers where id = ?", String.class, id));
    }

    @ParameterizedTest
    @CsvSource({"-1, 0, BLOCKED", "0, 1, CLEARED", "1, 1, CLEARED"})
    void transitionBlockedToClearedHoldsWhileTheDeadlineIsNotPast(
            long deadlineOffsetMillis, int updated, TransferStatus expected) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        UUID id = transferWithConfirmationDeadlines(TransferStatus.BLOCKED, now.plusMillis(deadlineOffsetMillis));

        assertThat(transfers.transitionBlockedToCleared(id, now, "CONFIRM", "RETRY"))
                .isEqualTo(updated);

        assertThat(statusOf(id)).isEqualTo(expected);
    }

    @Test
    void transitionBlockedToClearedFollowsTheConfirmationDeadlineWhateverRowsCameAfter() {
        Instant now = Instant.now();
        UUID id = blockedTransfer(now.minus(1, ChronoUnit.HOURS), now.plus(1, ChronoUnit.HOURS));
        jdbcTemplate.update("insert into saga_steps (transfer_id, step, outcome) values (?, 'SCREEN', 'OK')", id);

        assertThat(transfers.transitionBlockedToCleared(id, now, "CONFIRM", "RETRY"))
                .isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(
            value = TransferStatus.class,
            names = {"BLOCKED"},
            mode = EnumSource.Mode.EXCLUDE)
    void transitionBlockedToClearedLeavesAnyOtherStatusAlone(TransferStatus status) {
        Instant now = Instant.now();
        UUID id = transferWithConfirmationDeadlines(status, now.plus(1, ChronoUnit.HOURS));

        assertThat(transfers.transitionBlockedToCleared(id, now, "CONFIRM", "RETRY"))
                .isZero();

        assertThat(statusOf(id)).isEqualTo(status);
    }

    @Test
    void transitionBlockedToClearedLeavesATransferWithoutAnOpenWindowAlone() {
        UUID id = transferWithConfirmationDeadlines(TransferStatus.BLOCKED);

        assertThat(transfers.transitionBlockedToCleared(id, Instant.now(), "CONFIRM", "RETRY"))
                .isZero();
    }

    @Test
    void aTransferAlreadyLoadedIsReadAsClearedAfterTheTransition() {
        Instant now = Instant.now();
        UUID id = transferWithConfirmationDeadlines(TransferStatus.BLOCKED, now.plus(1, ChronoUnit.HOURS));
        assertThat(transfers.findById(id).orElseThrow().getStatus()).isEqualTo(TransferStatus.BLOCKED);

        transfers.transitionBlockedToCleared(id, now, "CONFIRM", "RETRY");

        assertThat(transfers.findById(id).orElseThrow().getStatus()).isEqualTo(TransferStatus.CLEARED);
    }

    private void insertWithStatus(TransferStatus status) {
        UUID id = UUID.randomUUID();
        insertRaw(id, UUID.randomUUID(), UUID.randomUUID());
        jdbcTemplate.update("update transfers set status = ? where id = ?", status.name(), id);
    }

    private Map<TransferStatus, Long> unsettledCounts() {
        return transfers.computeUnsettledCountByStatus().stream()
                .collect(Collectors.toMap(
                        TransferJpaRepository.StatusCount::getStatus, TransferJpaRepository.StatusCount::getTotal));
    }

    @Test
    void theUnsettledTransfersAreCountedByStatusAndTheSettledOnesAreNot() {
        Map<TransferStatus, Long> before = unsettledCounts();
        for (TransferStatus status : List.of(
                TransferStatus.INITIATED,
                TransferStatus.SCREENING,
                TransferStatus.SCREENING,
                TransferStatus.CLEARED,
                TransferStatus.CLEARED,
                TransferStatus.CLEARED,
                TransferStatus.BLOCKED,
                TransferStatus.POSTED,
                TransferStatus.FAILED)) {
            insertWithStatus(status);
        }

        Map<TransferStatus, Long> after = unsettledCounts();

        assertThat(after.keySet())
                .containsExactlyInAnyOrder(
                        TransferStatus.INITIATED,
                        TransferStatus.SCREENING,
                        TransferStatus.CLEARED,
                        TransferStatus.BLOCKED);
        assertThat(after.get(TransferStatus.INITIATED) - before.getOrDefault(TransferStatus.INITIATED, 0L))
                .isEqualTo(1);
        assertThat(after.get(TransferStatus.SCREENING) - before.getOrDefault(TransferStatus.SCREENING, 0L))
                .isEqualTo(2);
        assertThat(after.get(TransferStatus.CLEARED) - before.getOrDefault(TransferStatus.CLEARED, 0L))
                .isEqualTo(3);
        assertThat(after.get(TransferStatus.BLOCKED) - before.getOrDefault(TransferStatus.BLOCKED, 0L))
                .isEqualTo(1);
    }

    // The query lists its statuses as literals so that Postgres can match the partial index predicate:
    // this keeps that list equal to the statuses the gauge declares.
    @ParameterizedTest
    @EnumSource(TransferStatus.class)
    void aTransferIsCountedAsUnsettledExactlyWhenItsStatusIsNotSettled(TransferStatus status) {
        long before = unsettledCounts().getOrDefault(status, 0L);
        insertWithStatus(status);

        long after = unsettledCounts().getOrDefault(status, 0L);

        assertThat(after - before).isEqualTo(status.isSettled() ? 0 : 1);
    }

    // The index's predicate lists its statuses as literals too, in a migration: this keeps that list
    // equal to the statuses that are not settled, so the count's query keeps matching it.
    @Test
    void theInFlightIndexHoldsExactlyTheStatusesThatAreNotSettled() {
        String definition = jdbcTemplate.queryForObject(
                "select indexdef from pg_indexes where indexname = 'idx_transfers_in_flight'", String.class);

        List<String> indexedStatuses = Pattern.compile("'([A-Z_]+)'")
                .matcher(definition)
                .results()
                .map(match -> match.group(1))
                .toList();

        assertThat(indexedStatuses)
                .containsExactlyInAnyOrderElementsOf(Stream.of(TransferStatus.values())
                        .filter(status -> !status.isSettled())
                        .map(TransferStatus::name)
                        .toList());
    }
}
