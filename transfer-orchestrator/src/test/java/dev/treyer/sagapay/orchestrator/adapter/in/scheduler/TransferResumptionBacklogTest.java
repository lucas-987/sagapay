package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.in.ResumeStuckTransfersUseCase;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** A backlog of several batches, resumed with several ledger calls at once. */
@Import({TestcontainersConfiguration.class, TransferResumptionBacklogTest.RecordingLedgerConfig.class})
// Only the explicit calls may run the job.
@TestPropertySource(
        properties = {
            "saga.resumption.grace-period-ms=0",
            "saga.resumption.interval-ms=3600000",
            "saga.resumption.batch-size=4",
            "saga.resumption.max-parallel-ledger-calls=2",
            "saga.resumption.claim-duration-ms=60000"
        })
@SpringBootTest
class TransferResumptionBacklogTest {

    // Replaced so that it does not run at startup, alongside the first test.
    @MockitoBean
    private TransferResumptionJob scheduledResumption;

    @Autowired
    private ResumeStuckTransfersUseCase resumption;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RecordingLedger ledger;

    @Autowired
    private TransactionTemplate transaction;

    @BeforeEach
    void cleanSlate() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        ledger.reset();
    }

    @Test
    void oneRunResumesABacklogOfSeveralBatches() {
        List<String> transfers = insertStuckTransfers(TransferStatus.INITIATED, 10);

        int resumed = resumption.resumeStuckTransfers();

        assertThat(resumed).isEqualTo(10);
        assertThat(ledger.calls()).containsExactlyInAnyOrderElementsOf(transfers);
        assertThat(countInStatus(TransferStatus.SCREENING)).isEqualTo(10);
    }

    @Test
    void theCallsInFlightReachTheLimitAndNeverExceedIt() {
        insertStuckTransfers(TransferStatus.INITIATED, 8);
        ledger.holdCallsInGroupsOf(2);
        ledger.awaitCallBeyond(2);

        int resumed = resumption.resumeStuckTransfers();

        assertThat(resumed).isEqualTo(8);
        assertThat(ledger.highestCallsInFlight()).isEqualTo(2);
    }

    @Test
    void oneRunTakesABatchOfEachKindInTurn() {
        Map<String, TransferStatus> kinds = new HashMap<>();
        for (TransferStatus kind : List.of(TransferStatus.INITIATED, TransferStatus.CLEARED, TransferStatus.FAILED)) {
            insertStuckTransfers(kind, 6).forEach(id -> kinds.put(id, kind));
        }
        jdbcTemplate.update("update transfers set release_pending = (status = 'FAILED')");

        int resumed = resumption.resumeStuckTransfers();

        assertThat(resumed).isEqualTo(18);
        assertThat(ledger.calls().stream().map(kinds::get))
                .containsExactlyElementsOf(Stream.of(
                                Collections.nCopies(4, TransferStatus.INITIATED),
                                Collections.nCopies(4, TransferStatus.CLEARED),
                                Collections.nCopies(4, TransferStatus.FAILED),
                                Collections.nCopies(2, TransferStatus.INITIATED),
                                Collections.nCopies(2, TransferStatus.CLEARED),
                                Collections.nCopies(2, TransferStatus.FAILED))
                        .flatMap(List::stream)
                        .toList());
    }

    @Test
    void aTransferThatBecomesStuckDuringARunWaitsForTheNextOne() {
        List<String> stuckBefore = insertStuckTransfers(TransferStatus.INITIATED, 4);
        List<String> stuckDuring = new CopyOnWriteArrayList<>();
        ledger.runOnFirstCall(() -> stuckDuring.addAll(insertStuckTransfers(TransferStatus.INITIATED, 1)));

        assertThat(resumption.resumeStuckTransfers()).isEqualTo(4);
        assertThat(ledger.calls()).containsExactlyInAnyOrderElementsOf(stuckBefore);

        ledger.reset();
        assertThat(resumption.resumeStuckTransfers()).isEqualTo(1);
        assertThat(ledger.calls()).containsExactlyElementsOf(stuckDuring);
    }

    @Test
    void aTransferLockedByAnotherTransactionIsPassedOverWithoutWaiting() {
        String locked = insertStuckTransfers(TransferStatus.INITIATED, 1).getFirst();
        List<String> free = insertStuckTransfers(TransferStatus.INITIATED, 2);

        transaction.executeWithoutResult(status -> {
            jdbcTemplate.queryForList("select id from transfers where id = ?::uuid for update", locked);

            assertThat(CompletableFuture.supplyAsync(resumption::resumeStuckTransfers))
                    .succeedsWithin(Duration.ofSeconds(10))
                    .isEqualTo(2);
        });

        assertThat(ledger.calls()).containsExactlyInAnyOrderElementsOf(free);
    }

    @Test
    void twoRunsAtTheSameTimeShareTheBacklogAndCallTheLedgerOncePerTransfer() {
        List<String> transfers = insertStuckTransfers(TransferStatus.INITIATED, 8);
        // Four calls in flight at once are more than the limit of one run, so both runs are in them.
        ledger.holdCallsInGroupsOf(4);

        CompletableFuture<Integer> one = CompletableFuture.supplyAsync(resumption::resumeStuckTransfers);
        CompletableFuture<Integer> other = CompletableFuture.supplyAsync(resumption::resumeStuckTransfers);

        assertThat(List.of(one.join(), other.join())).containsExactly(4, 4);
        assertThat(ledger.calls()).containsExactlyInAnyOrderElementsOf(transfers);
        assertThat(countInStatus(TransferStatus.SCREENING)).isEqualTo(8);
    }

    @Test
    void aRunStopsWhenTheLedgerStopsAgainAndTheNextRunTakesTheRestAtOnce() {
        insertStuckTransfers(TransferStatus.INITIATED, 12);
        ledger.stopAfterCalls(4);

        int resumedBeforeTheStop = resumption.resumeStuckTransfers();

        assertThat(resumedBeforeTheStop).isEqualTo(4);
        // The calls already in flight end, and no other one starts.
        assertThat(ledger.calls()).hasSizeBetween(5, 6);
        assertThat(countInStatus(TransferStatus.INITIATED)).isEqualTo(8);

        ledger.reset();
        int resumedAfterTheStop = resumption.resumeStuckTransfers();

        assertThat(resumedAfterTheStop).isEqualTo(8);
        assertThat(countInStatus(TransferStatus.SCREENING)).isEqualTo(12);
    }

    @Test
    void aTransferThatFailsDoesNotHoldTheOthersBackAndIsRetriedOnceItsClaimExpires() {
        String failing = insertStuckTransfers(TransferStatus.INITIATED, 1).getFirst();
        insertStuckTransfers(TransferStatus.INITIATED, 9);
        ledger.failFor(Set.of(failing));

        assertThat(resumption.resumeStuckTransfers()).isEqualTo(9);
        assertThat(countInStatus(TransferStatus.SCREENING)).isEqualTo(9);

        ledger.reset();
        assertThat(resumption.resumeStuckTransfers()).isZero();
        assertThat(ledger.calls()).isEmpty();

        expireClaims();
        assertThat(resumption.resumeStuckTransfers()).isEqualTo(1);
        assertThat(ledger.calls()).containsExactly(failing);
    }

    @Test
    void aBatchInWhichEveryTransferFailsEndsTheRun() {
        List<String> transfers = insertStuckTransfers(TransferStatus.INITIATED, 6);
        ledger.failFor(Set.copyOf(transfers));

        assertThat(resumption.resumeStuckTransfers()).isZero();
        assertThat(ledger.calls()).hasSize(4);

        assertThat(resumption.resumeStuckTransfers()).isZero();
        assertThat(ledger.calls()).containsExactlyInAnyOrderElementsOf(transfers);
    }

    @ParameterizedTest(name = "{0}, release pending: {1}")
    @CsvSource({"INITIATED, false", "CLEARED, false", "FAILED, true"})
    void aTransferClaimedByAnotherInstanceIsLeftToItUntilTheClaimExpires(
            TransferStatus status, boolean releasePending) {
        String transfer = insertStuckTransfers(status, 1).getFirst();
        jdbcTemplate.update(
                "update transfers set release_pending = ?, resumption_claimed_until = ?",
                releasePending,
                Timestamp.from(Instant.now().plusSeconds(60)));

        assertThat(resumption.resumeStuckTransfers()).isZero();
        assertThat(ledger.calls()).isEmpty();

        expireClaims();

        assertThat(resumption.resumeStuckTransfers()).isEqualTo(1);
        assertThat(ledger.calls()).containsExactly(transfer);
    }

    private void expireClaims() {
        jdbcTemplate.update("update transfers set resumption_claimed_until = now() - interval '1 second'");
    }

    private long countInStatus(TransferStatus status) {
        return jdbcTemplate.queryForObject(
                "select count(*) from transfers where status = ?", Long.class, status.name());
    }

    private List<String> insertStuckTransfers(TransferStatus status, int count) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                        recipient_id, recipient_account_id, amount, currency, status, failure_reason, reservation_id)
                    values (?, ?, ?, ?, ?, ?, ?, 'EUR', ?, ?, ?)
                    """,
                    id,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    new BigDecimal("25.0000"),
                    status.name(),
                    status == TransferStatus.FAILED ? "POST_REJECTED" : null,
                    status == TransferStatus.INITIATED ? null : UUID.randomUUID());
            ids.add(id.toString());
        }
        return ids;
    }

    @TestConfiguration
    static class RecordingLedgerConfig {
        @Bean
        @Primary
        RecordingLedger recordingLedger() {
            return new RecordingLedger();
        }
    }

    /** Records the transfer of each call, and how many calls were in flight at once. */
    static class RecordingLedger implements LedgerFundsPort {
        private final ConcurrentLinkedQueue<String> calls = new ConcurrentLinkedQueue<>();
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger highestInFlight = new AtomicInteger();
        private final AtomicInteger started = new AtomicInteger();
        private final Set<String> failing = ConcurrentHashMap.newKeySet();
        private volatile CyclicBarrier group;
        private volatile CountDownLatch surplusCall;
        private volatile int limit;
        private final AtomicReference<Runnable> onFirstCall = new AtomicReference<>();
        private volatile int callsBeforeStop;

        void reset() {
            calls.clear();
            highestInFlight.set(0);
            started.set(0);
            failing.clear();
            group = null;
            surplusCall = null;
            onFirstCall.set(null);
            callsBeforeStop = Integer.MAX_VALUE;
        }

        /** A call returns only once that many are in flight, so that they cannot run one by one. */
        void holdCallsInGroupsOf(int size) {
            group = new CyclicBarrier(size);
        }

        /** Holds the calls in flight a while, so that one more than the limit has time to join them. */
        void awaitCallBeyond(int inFlightLimit) {
            limit = inFlightLimit;
            surplusCall = new CountDownLatch(1);
        }

        void runOnFirstCall(Runnable action) {
            onFirstCall.set(action);
        }

        void stopAfterCalls(int count) {
            callsBeforeStop = count;
        }

        void failFor(Set<String> transferIds) {
            failing.addAll(transferIds);
        }

        List<String> calls() {
            return List.copyOf(calls);
        }

        int highestCallsInFlight() {
            return highestInFlight.get();
        }

        private void call(String transferId) {
            calls.add(transferId);
            int current = inFlight.incrementAndGet();
            highestInFlight.accumulateAndGet(current, Math::max);
            try {
                Runnable action = onFirstCall.getAndSet(null);
                if (action != null) {
                    action.run();
                }
                if (surplusCall != null && current > limit) {
                    surplusCall.countDown();
                }
                if (group != null) {
                    group.await(10, TimeUnit.SECONDS);
                }
                // Once no surplus call has come, the later calls are not held again.
                if (surplusCall != null && !surplusCall.await(1, TimeUnit.SECONDS)) {
                    surplusCall.countDown();
                }
                if (started.incrementAndGet() > callsBeforeStop) {
                    throw new LedgerUnavailableException(new IllegalStateException("ledger stopped"));
                }
                if (failing.contains(transferId)) {
                    throw new IllegalStateException("broken transfer");
                }
            } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException("the expected calls were not in flight together", e);
            } finally {
                inFlight.decrementAndGet();
            }
        }

        @Override
        public TransferReservationResult reserveFunds(
                String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            call(transferId);
            return new TransferReservationResult.Ok(
                    UUID.randomUUID(), Instant.now().plusSeconds(300));
        }

        @Override
        public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            call(transferId);
        }

        @Override
        public void releaseReservation(String transferId, UUID reservationId) {
            call(transferId);
        }
    }
}
