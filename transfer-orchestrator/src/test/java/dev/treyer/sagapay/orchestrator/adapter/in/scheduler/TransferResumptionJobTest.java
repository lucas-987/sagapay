package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferJpaRepository;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Transfers are inserted directly in their stuck state, so only the resumption job can
 * move them on. */
@Import({TestcontainersConfiguration.class, TransferResumptionJobTest.FakeLedgerFundsPortConfig.class})
// Only the explicit calls may run the job.
@TestPropertySource(
        properties = {
            "saga.resumption.grace-period-ms=0",
            "saga.resumption.interval-ms=3600000",
            "saga.resumption.max-parallel-ledger-calls=1"
        })
@SpringBootTest
class TransferResumptionJobTest {

    @Autowired
    private TransferResumptionJob resumptionJob;

    @Autowired
    private TransferJpaRepository transferRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransferSagaStepStorePort transferSagaStepStore;

    @Autowired
    private FakeLedgerFundsPort fakeLedgerFundsPort;

    /** With no grace period, every run sees every leftover row. */
    @BeforeEach
    void cleanSlate() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        fakeLedgerFundsPort.reset();
    }

    private UUID forceTransferInto(TransferStatus status) {
        UUID id = UUID.randomUUID();
        UUID senderAccountId = UUID.randomUUID();
        UUID recipientAccountId = UUID.randomUUID();
        UUID reservationId = status == TransferStatus.INITIATED ? null : UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, reservation_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                senderAccountId,
                UUID.randomUUID(),
                recipientAccountId,
                new BigDecimal("25.0000"),
                "EUR",
                status.name(),
                reservationId);
        return id;
    }

    private UUID forceFailedTransferWithRelease(String... releaseOutcomes) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, failure_reason, reservation_id,
                    release_pending)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'FAILED', 'POST_REJECTED', ?, ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                UUID.randomUUID(),
                releaseOutcomes.length > 0 && "RETRY".equals(releaseOutcomes[releaseOutcomes.length - 1]));
        for (String outcome : releaseOutcomes) {
            jdbcTemplate.update(
                    "insert into saga_steps (transfer_id, step, outcome) values (?, 'RELEASE', ?)", id, outcome);
        }
        return id;
    }

    private List<String> releaseOutcomes(UUID transferId) {
        return jdbcTemplate.queryForList(
                "select outcome from saga_steps where transfer_id = ? and step = 'RELEASE' order by id",
                String.class,
                transferId);
    }

    private Transfer reload(UUID transferId) {
        return transferRepository.findById(transferId).orElseThrow();
    }

    @Test
    @Tag("M3-S05")
    @DisplayName("A cleared transfer whose posting was interrupted is posted by recovery")
    void resumptionPostsAClearedTransferOnceAndNeverAScreeningOne() {
        UUID cleared = forceTransferInto(TransferStatus.CLEARED);
        UUID screening = forceTransferInto(TransferStatus.SCREENING);

        resumptionJob.resumeStuckTransfers();
        resumptionJob.resumeStuckTransfers();

        assertThat(reload(cleared).getStatus()).isEqualTo(TransferStatus.POSTED);
        assertThat(reload(screening).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(fakeLedgerFundsPort.postedTransferIds()).containsExactly(cleared.toString());
        assertThat(fakeLedgerFundsPort.reserveFundsCallCount()).isZero();
    }

    /** The eager call runs on a background task after the 202, so a crash can
     * leave the transfer INITIATED before the ledger is ever called. */
    @Test
    void resumptionAloneReservesATransferStuckInInitiatedPastTheGracePeriodAndHoldsItForScreening() {
        UUID transferId = forceTransferInto(TransferStatus.INITIATED);

        resumptionJob.resumeStuckTransfers();

        assertThat(reload(transferId).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(fakeLedgerFundsPort.reserveFundsCallCount()).isEqualTo(1);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
    }

    /** For instance an expired reservation: retrying can never succeed. */
    @Test
    void resumptionFailsAClearedTransferTheLedgerRefusesToPost() {
        UUID transferId = forceTransferInto(TransferStatus.CLEARED);
        fakeLedgerFundsPort.willFailPost(new LedgerRejectedException(
                new TransferSagaStep.Rejection("NOT_FOUND", "no matching reservation"), null));

        resumptionJob.resumeStuckTransfers();

        assertThat(reload(transferId).getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(reload(transferId).getFailureReason()).isEqualTo(TransferFailureReason.POST_REJECTED);

        resumptionJob.resumeStuckTransfers();
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isEqualTo(1);
    }

    @Test
    void resumptionStopsAtTheFirstUnavailableLedgerCallAndLeavesTransfersForTheNextRun() {
        UUID first = forceTransferInto(TransferStatus.INITIATED);
        UUID second = forceTransferInto(TransferStatus.INITIATED);
        UUID cleared = forceTransferInto(TransferStatus.CLEARED);
        fakeLedgerFundsPort.willFailReserve(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        resumptionJob.resumeStuckTransfers();

        assertThat(fakeLedgerFundsPort.reserveFundsCallCount()).isEqualTo(1);
        assertThat(fakeLedgerFundsPort.postTransferCallCount()).isZero();
        assertThat(reload(first).getStatus()).isEqualTo(TransferStatus.INITIATED);
        assertThat(reload(second).getStatus()).isEqualTo(TransferStatus.INITIATED);
        assertThat(reload(cleared).getStatus()).isEqualTo(TransferStatus.CLEARED);

        fakeLedgerFundsPort.reset(); // ledger back

        resumptionJob.resumeStuckTransfers();

        assertThat(reload(first).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(reload(second).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(reload(cleared).getStatus()).isEqualTo(TransferStatus.POSTED);
    }

    @Test
    void resumptionReleasesTheReservationOfAFailedTransferWhoseReleaseWasLeftPending() {
        UUID transferId = forceFailedTransferWithRelease("RETRY");

        resumptionJob.resumeStuckTransfers();

        assertThat(fakeLedgerFundsPort.releaseCallCount()).isEqualTo(1);
        assertThat(releaseOutcomes(transferId)).containsExactly("RETRY", "COMPENSATED");

        resumptionJob.resumeStuckTransfers();
        assertThat(fakeLedgerFundsPort.releaseCallCount()).isEqualTo(1);
    }

    @Tag("M3-S35")
    @DisplayName("A release interrupted by a ledger outage is retried until done")
    @Test
    void resumptionKeepsRetryingTheReleaseWhileTheLedgerIsUnavailable() {
        UUID transferId = forceFailedTransferWithRelease("RETRY");
        fakeLedgerFundsPort.willFailRelease(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        resumptionJob.resumeStuckTransfers();

        assertThat(releaseOutcomes(transferId)).containsExactly("RETRY");

        fakeLedgerFundsPort.reset(); // ledger back
        resumptionJob.resumeStuckTransfers();

        assertThat(releaseOutcomes(transferId)).containsExactly("RETRY", "COMPENSATED");
    }

    @Tag("M3-S36")
    @DisplayName("A release the ledger refuses is not retried")
    @Test
    void resumptionDoesNotRetryAReleaseTheLedgerRefused() {
        UUID transferId = forceFailedTransferWithRelease("RETRY");
        fakeLedgerFundsPort.willFailRelease(
                new LedgerRejectedException(new TransferSagaStep.Rejection("INVALID_ARGUMENT", "bad id"), null));

        resumptionJob.resumeStuckTransfers();
        resumptionJob.resumeStuckTransfers();

        assertThat(fakeLedgerFundsPort.releaseCallCount()).isEqualTo(1);
        assertThat(releaseOutcomes(transferId)).containsExactly("RETRY", "FAILED");
        assertThat(transferSagaStepStore.listStepsOfTransfer(transferId))
                .last()
                .isInstanceOfSatisfying(
                        TransferSagaStep.Release.Rejected.class,
                        step -> assertThat(step.rejection())
                                .isEqualTo(new TransferSagaStep.Rejection("INVALID_ARGUMENT", "bad id")));
    }

    @Test
    void resumptionIgnoresFailedTransfersWithNothingToRelease() {
        forceFailedTransferWithRelease("RETRY", "COMPENSATED");
        forceFailedTransferWithRelease();

        resumptionJob.resumeStuckTransfers();

        assertThat(fakeLedgerFundsPort.releaseCallCount()).isZero();
    }

    @Test
    void resumptionStopsReleasingAtTheFirstUnavailableLedgerCall() {
        forceFailedTransferWithRelease("RETRY");
        forceFailedTransferWithRelease("RETRY");
        fakeLedgerFundsPort.willFailRelease(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        resumptionJob.resumeStuckTransfers();

        assertThat(fakeLedgerFundsPort.releaseCallCount()).isEqualTo(1);
    }

    @TestConfiguration
    static class FakeLedgerFundsPortConfig {
        @Bean
        @Primary
        FakeLedgerFundsPort fakeLedgerFundsPort() {
            return new FakeLedgerFundsPort();
        }
    }

    static class FakeLedgerFundsPort implements LedgerFundsPort {
        private RuntimeException reserveFailure;
        private RuntimeException postFailure;
        private int reserveFundsCallCount = 0;
        private final List<String> postedTransferIds = new ArrayList<>();
        private RuntimeException releaseFailure;
        private int releaseCallCount = 0;

        void willFailRelease(RuntimeException failure) {
            this.releaseFailure = failure;
        }

        int releaseCallCount() {
            return releaseCallCount;
        }

        void willFailReserve(RuntimeException failure) {
            this.reserveFailure = failure;
        }

        void willFailPost(RuntimeException failure) {
            this.postFailure = failure;
        }

        void reset() {
            reserveFailure = null;
            postFailure = null;
            releaseFailure = null;
            releaseCallCount = 0;
            reserveFundsCallCount = 0;
            postedTransferIds.clear();
        }

        int reserveFundsCallCount() {
            return reserveFundsCallCount;
        }

        int postTransferCallCount() {
            return postedTransferIds.size();
        }

        List<String> postedTransferIds() {
            return postedTransferIds;
        }

        @Override
        public TransferReservationResult reserveFunds(
                String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            reserveFundsCallCount++;
            if (reserveFailure != null) {
                throw reserveFailure;
            }
            return new TransferReservationResult.Ok(
                    UUID.randomUUID(), Instant.now().plusSeconds(300));
        }

        @Override
        public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            postedTransferIds.add(transferId);
            if (postFailure != null) {
                throw postFailure;
            }
        }

        @Override
        public void releaseReservation(String transferId, UUID reservationId) {
            releaseCallCount++;
            if (releaseFailure != null) {
                throw releaseFailure;
            }
        }
    }
}
