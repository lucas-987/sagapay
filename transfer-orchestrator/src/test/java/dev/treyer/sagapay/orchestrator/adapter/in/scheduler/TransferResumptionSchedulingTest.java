package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@Import(TestcontainersConfiguration.class)
@TestPropertySource(
        properties = {
            "saga.resumption.grace-period-ms=0",
            "saga.resumption.interval-ms=100",
            "saga.expiry.interval-ms=100"
        })
@SpringBootTest
// Its jobs run every few milliseconds: the context must not outlive the class in the test cache.
@DirtiesContext
class TransferResumptionSchedulingTest {

    private final CountDownLatch ledgerAnswers = new CountDownLatch(1);
    private final CountDownLatch callWaiting = new CountDownLatch(1);

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    @AfterEach
    void letTheLedgerAnswer() {
        ledgerAnswers.countDown();
    }

    @Test
    void aResumptionRunWaitingOnTheLedgerDoesNotHoldTheOtherScheduledJobsBack() throws InterruptedException {
        when(ledgerFunds.reserveFunds(anyString(), any(), any(), any(Money.class)))
                .thenAnswer(call -> {
                    callWaiting.countDown();
                    ledgerAnswers.await(30, TimeUnit.SECONDS);
                    return new TransferReservationResult.Ok(
                            UUID.randomUUID(), Instant.now().plusSeconds(300));
                });
        insertTransfer("INITIATED");
        assertThat(callWaiting.await(10, TimeUnit.SECONDS)).isTrue();

        UUID overdue = insertTransfer("SCREENING");
        jdbcTemplate.update(
                "insert into saga_steps (transfer_id, step, outcome, deadline) "
                        + "values (?, 'SCREEN', 'RETRY', now() - interval '1 second')",
                overdue);

        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                                "select status from transfers where id = ?", String.class, overdue))
                        .isEqualTo("FAILED"));
    }

    private UUID insertTransfer(String status) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, reservation_id)
                values (?, ?, ?, ?, ?, ?, ?, 'EUR', ?, ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                status,
                "INITIATED".equals(status) ? null : UUID.randomUUID());
        return id;
    }
}
