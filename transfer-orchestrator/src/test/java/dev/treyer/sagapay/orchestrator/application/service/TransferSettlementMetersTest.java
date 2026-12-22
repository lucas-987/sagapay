package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, TransferSagaServiceTest.FakeLedgerFundsPortConfig.class})
@SpringBootTest(properties = {"saga.expiry.interval-ms=3600000", "saga.resumption.interval-ms=3600000"})
class TransferSettlementMetersTest {

    @Autowired
    private TransferSagaService transferSagaService;

    @Autowired
    private TransferSagaTransitionWriter writer;

    @Autowired
    private FakeLedgerFundsPort fakeLedgerFundsPort;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry registry;

    // Left in place, a raw transfer would be picked up by the resumption of another test.
    private final List<UUID> insertedTransfers = new ArrayList<>();

    @BeforeEach
    void resetFakeLedger() {
        fakeLedgerFundsPort.reset();
    }

    @AfterEach
    void deleteInsertedTransfers() {
        insertedTransfers.forEach(id -> jdbcTemplate.update("delete from transfers where id = ?", id));
    }

    private double unsettled(String status) {
        return registry.get("transfer.unsettled").tag("status", status).gauge().value();
    }

    private double settled(String outcome) {
        return registry.get("transfer.settled")
                .tag("outcome", outcome)
                .counter()
                .count();
    }

    private Transfer initiate() {
        return transferSagaService
                .initiateTransfer(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Money.newInstance("80.00", "EUR"),
                        UUID.randomUUID(),
                        null)
                .transfer();
    }

    private Transfer clearedTransfer() {
        Transfer transfer = initiate();
        transferSagaService.advanceTransfer(transfer.getId());
        writer.tryApplyScreeningCleared(clearedResult(transfer.getId()));
        return transfer;
    }

    private static ScreeningResult clearedResult(UUID transferId) {
        return new ScreeningResult(
                UUID.randomUUID(), transferId, ScreeningDecision.CLEARED, new BigDecimal("0.1500"), List.of());
    }

    private void insertWithStatus(String status) {
        UUID id = UUID.randomUUID();
        insertedTransfers.add(id);
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status)
                values (?, ?, ?, ?, ?, ?, 10, 'EUR', ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                status);
    }

    @Test
    void theGaugeCountsTheTransfersOfEachStateWaitingToSettle() {
        double initiated = unsettled("initiated");
        double screening = unsettled("screening");
        double cleared = unsettled("cleared");
        double blocked = unsettled("blocked");

        for (String status : List.of(
                "INITIATED",
                "SCREENING",
                "SCREENING",
                "CLEARED",
                "CLEARED",
                "CLEARED",
                "BLOCKED",
                "POSTED",
                "FAILED")) {
            insertWithStatus(status);
        }

        assertThat(unsettled("initiated")).isEqualTo(initiated + 1);
        assertThat(unsettled("screening")).isEqualTo(screening + 2);
        assertThat(unsettled("cleared")).isEqualTo(cleared + 3);
        assertThat(unsettled("blocked")).isEqualTo(blocked + 1);
    }

    @Test
    void aPostedTransferLeavesTheClearedStateAndCountsOncePosted() {
        Transfer transfer = clearedTransfer();
        double cleared = unsettled("cleared");
        double posted = settled("posted");
        double failed = settled("failed");

        transferSagaService.postClearedTransfer(transfer.getId());

        assertThat(unsettled("cleared")).isEqualTo(cleared - 1);
        assertThat(settled("posted")).isEqualTo(posted + 1);
        assertThat(settled("failed")).isEqualTo(failed);
    }

    @Test
    void aPostingRetriedOrAScreeningResultReplayedAfterThePostingCountsNothingMore() {
        Transfer transfer = clearedTransfer();
        ScreeningResult result = clearedResult(transfer.getId());
        transferSagaService.postClearedTransfer(transfer.getId());
        double posted = settled("posted");

        transferSagaService.postClearedTransfer(transfer.getId());
        transferSagaService.applyScreeningResult(result);
        transferSagaService.resumeStuckTransfers();

        assertThat(settled("posted")).isEqualTo(posted);
    }

    @Test
    void aTransferThatFailsLeavesItsStateAndCountsOnceFailedWhateverTheRetries() {
        fakeLedgerFundsPort.willReserve(new TransferReservationResult.InsufficientFunds());
        Transfer transfer = initiate();
        double initiated = unsettled("initiated");
        double failed = settled("failed");
        double posted = settled("posted");

        transferSagaService.advanceTransfer(transfer.getId());
        transferSagaService.advanceTransfer(transfer.getId());

        assertThat(unsettled("initiated")).isEqualTo(initiated - 1);
        assertThat(settled("failed")).isEqualTo(failed + 1);
        assertThat(settled("posted")).isEqualTo(posted);
    }

    @Test
    void aTransferThatTimesOutInScreeningCountsOnceFailedWhateverTheExpiryRuns() {
        Transfer transfer = initiate();
        transferSagaService.advanceTransfer(transfer.getId());
        jdbcTemplate.update(
                "update saga_steps set deadline = now() - interval '1 second' "
                        + "where transfer_id = ? and step = 'SCREEN' and outcome = 'RETRY'",
                transfer.getId());
        double screening = unsettled("screening");
        double failed = settled("failed");

        transferSagaService.expireOverdueTransfers();
        transferSagaService.expireOverdueTransfers();

        assertThat(unsettled("screening")).isEqualTo(screening - 1);
        assertThat(settled("failed")).isEqualTo(failed + 1);
    }
}
