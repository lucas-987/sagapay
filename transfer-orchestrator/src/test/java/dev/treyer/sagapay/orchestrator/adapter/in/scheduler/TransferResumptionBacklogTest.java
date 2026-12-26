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

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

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

        int resumed = resumption.resumeStuckTransfers();

        assertThat(resumed).isEqualTo(8);
        assertThat(ledger.highestCallsInFlight()).isEqualTo(2);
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
        private volatile int callsBeforeStop;

        void reset() {
            calls.clear();
            highestInFlight.set(0);
            started.set(0);
            failing.clear();
            group = null;
            callsBeforeStop = Integer.MAX_VALUE;
        }

        /** A call returns only once that many are in flight, so that they cannot run one by one. */
        void holdCallsInGroupsOf(int size) {
            group = new CyclicBarrier(size);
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
            highestInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                if (group != null) {
                    group.await(10, TimeUnit.SECONDS);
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
