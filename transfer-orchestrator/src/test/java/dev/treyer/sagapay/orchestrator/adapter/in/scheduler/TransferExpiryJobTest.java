package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Transfers are inserted directly in their waiting state, so only the expiry job can
 * move them on. */
@Import(TestcontainersConfiguration.class)
// Only the explicit calls may run the job.
@TestPropertySource(properties = "saga.deadline.sweep-interval-ms=3600000")
@SpringBootTest
class TransferExpiryJobTest {

    @Autowired
    private TransferExpiryJob expiryJob;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    @BeforeEach
    void cleanSlate() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        Mockito.reset(ledgerFunds);
    }

    private UUID waitingTransfer(String status, long... screenDeadlineOffsetsSeconds) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, reservation_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                status,
                UUID.randomUUID());
        for (long offset : screenDeadlineOffsetsSeconds) {
            insertOpenWait(id, "SCREEN", offset);
        }
        return id;
    }

    private UUID blockedTransfer(long screeningOffsetSeconds, long confirmationOffsetSeconds) {
        UUID id = waitingTransfer("BLOCKED", screeningOffsetSeconds);
        insertOpenWait(id, "CONFIRM", confirmationOffsetSeconds);
        return id;
    }

    private void insertOpenWait(UUID transferId, String step, long offsetSeconds) {
        jdbcTemplate.update(
                "insert into saga_steps (transfer_id, step, outcome, deadline)"
                        + " values (?, ?, 'RETRY', now() + make_interval(secs => ?))",
                transferId,
                step,
                offsetSeconds);
    }

    private String statusOf(UUID transferId) {
        return jdbcTemplate.queryForObject("select status::text from transfers where id = ?", String.class, transferId);
    }

    private String failureReasonOf(UUID transferId) {
        return jdbcTemplate.queryForObject(
                "select failure_reason from transfers where id = ?", String.class, transferId);
    }

    private UUID reservationOf(UUID transferId) {
        return jdbcTemplate.queryForObject("select reservation_id from transfers where id = ?", UUID.class, transferId);
    }

    private List<String> releaseOutcomes(UUID transferId) {
        return jdbcTemplate.queryForList(
                "select outcome from saga_steps where transfer_id = ? and step = 'RELEASE' order by id",
                String.class,
                transferId);
    }

    @Test
    void expiryFailsOverdueTransfersOfBothWaitingStatusesAndReleasesEachReservationOnce() {
        UUID screening = waitingTransfer("SCREENING", -1);
        UUID blocked = blockedTransfer(-60, -1);

        expiryJob.expireOverdueTransfers();
        expiryJob.expireOverdueTransfers();

        assertThat(statusOf(screening)).isEqualTo("FAILED");
        assertThat(failureReasonOf(screening)).isEqualTo("SCREENING_TIMEOUT");
        assertThat(statusOf(blocked)).isEqualTo("FAILED");
        assertThat(failureReasonOf(blocked)).isEqualTo("VERIFICATION_EXPIRED");
        assertThat(releaseOutcomes(screening)).containsExactly("RETRY", "COMPENSATED");
        assertThat(releaseOutcomes(blocked)).containsExactly("RETRY", "COMPENSATED");
        verify(ledgerFunds, times(1)).releaseReservation(screening.toString(), reservationOf(screening));
        verify(ledgerFunds, times(1)).releaseReservation(blocked.toString(), reservationOf(blocked));
    }

    @Test
    void expiryLeavesTransfersBeforeTheirDeadlineAlone() {
        UUID screening = waitingTransfer("SCREENING", 3600);
        UUID blocked = blockedTransfer(-60, 3600);

        expiryJob.expireOverdueTransfers();

        assertThat(statusOf(screening)).isEqualTo("SCREENING");
        assertThat(statusOf(blocked)).isEqualTo("BLOCKED");
        verify(ledgerFunds, never()).releaseReservation(any(), any());
    }

    @Test
    void expiryStopsAtTheFirstUnavailableLedgerCallAndTheNextRunEndsTheOthers() {
        UUID first = waitingTransfer("SCREENING", -2);
        UUID second = waitingTransfer("SCREENING", -1);
        doThrow(new LedgerUnavailableException(new RuntimeException("deadline exceeded")))
                .when(ledgerFunds)
                .releaseReservation(any(), any());

        expiryJob.expireOverdueTransfers();

        verify(ledgerFunds, times(1)).releaseReservation(any(), any());
        assertThat(statusOf(first)).isEqualTo("FAILED");
        assertThat(statusOf(second)).isEqualTo("SCREENING");

        Mockito.reset(ledgerFunds); // ledger back
        expiryJob.expireOverdueTransfers();

        assertThat(statusOf(first)).isEqualTo("FAILED");
        assertThat(statusOf(second)).isEqualTo("FAILED");
    }
}
