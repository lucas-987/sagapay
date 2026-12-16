package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferJpaRepository;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.service.TransferSagaTransitionWriter.FlagOutcome;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

@Import({TestcontainersConfiguration.class, TransferBlockedOutboxTest.ReservingLedgerConfig.class})
@SpringBootTest(properties = {"saga.expiry.interval-ms=3600000", "saga.resumption.interval-ms=3600000"})
class TransferBlockedOutboxTest {

    private static final String BLOCKED_EVENT = "TransferBlocked";

    @Autowired
    private TransferSagaService transferSagaService;

    @Autowired
    private TransferSagaTransitionWriter writer;

    @Autowired
    private TransferJpaRepository transferRepository;

    @Autowired
    private ReservingLedgerFundsPort ledger;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;

    private final JsonMapper jsonMapper = new JsonMapper();
    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();

    private UUID initiated() {
        return transferSagaService
                .initiateTransfer(
                        sender,
                        UUID.randomUUID(),
                        recipient,
                        UUID.randomUUID(),
                        Money.newInstance("80.00", "EUR"),
                        UUID.randomUUID(),
                        null)
                .transfer()
                .getId();
    }

    private UUID screening(Instant reservationExpiresAt) {
        ledger.willReserveUntil(reservationExpiresAt);
        UUID id = initiated();
        transferSagaService.advanceTransfer(id);
        assertThat(statusOf(id)).isEqualTo(TransferStatus.SCREENING);
        return id;
    }

    private static ScreeningResult flagged(UUID transferId) {
        return new ScreeningResult(
                UUID.randomUUID(),
                transferId,
                ScreeningDecision.FLAGGED,
                new BigDecimal("0.9000"),
                List.of("VELOCITY"));
    }

    private TransferStatus statusOf(UUID id) {
        return transferRepository.findById(id).orElseThrow().getStatus();
    }

    private List<Map<String, Object>> outboxRows(UUID transferId, String eventType) {
        return jdbc.queryForList(
                "select partition_key, payload::text as payload from outbox where aggregate_id = ? and event_type = ?",
                transferId,
                eventType);
    }

    private Instant openScreenDeadline(UUID transferId) {
        return jdbc.queryForObject(
                        "select deadline from saga_steps where transfer_id = ? and step = 'CONFIRM' and outcome = 'RETRY'",
                        java.sql.Timestamp.class,
                        transferId)
                .toInstant();
    }

    private void assertOneBlockedRowFor(UUID id) {
        List<Map<String, Object>> rows = outboxRows(id, BLOCKED_EVENT);

        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().get("partition_key")).isEqualTo(sender.toString());
        assertThat(jsonMapper.readTree((String) rows.getFirst().get("payload")))
                .isEqualTo(jsonMapper.readTree("""
                        {"transferId":"%s","senderId":"%s","recipientId":"%s","amount":"80.0000",\
                        "currency":"EUR","eventType":"TransferBlocked","confirmationDeadline":"%s"}""".formatted(id, sender, recipient, openScreenDeadline(id))));
    }

    @Test
    @DisplayName("A flagged transfer moved to BLOCKED writes one TransferBlocked row")
    void aBlockedTransferWritesOneRow() {
        UUID id = screening(Instant.now().plusSeconds(600));

        assertThat(writer.applyScreeningFlaggedOrSkip(flagged(id))).isEqualTo(FlagOutcome.BLOCKED);

        assertThat(statusOf(id)).isEqualTo(TransferStatus.BLOCKED);
        assertOneBlockedRowFor(id);
    }

    @Test
    @DisplayName("A flagged transfer blocked with a shortened window writes one TransferBlocked row")
    void aShortenedBlockWritesOneRow() {
        Instant reservationExpiresAt = Instant.now().plusSeconds(60).truncatedTo(ChronoUnit.MICROS);
        UUID id = screening(reservationExpiresAt);

        assertThat(writer.applyScreeningFlaggedOrSkip(flagged(id))).isEqualTo(FlagOutcome.BLOCKED_SHORTENED);

        assertThat(statusOf(id)).isEqualTo(TransferStatus.BLOCKED);
        assertThat(openScreenDeadline(id)).isEqualTo(reservationExpiresAt.minusMillis(5000));
        assertOneBlockedRowFor(id);
    }

    @Test
    @DisplayName("A flagged transfer with no time left fails and writes no TransferBlocked row")
    void anExpiredFlagWritesNoBlockedRow() {
        UUID id = screening(Instant.now().plusSeconds(2));

        assertThat(writer.applyScreeningFlaggedOrSkip(flagged(id))).isEqualTo(FlagOutcome.EXPIRED);

        assertThat(statusOf(id)).isEqualTo(TransferStatus.FAILED);
        assertThat(outboxRows(id, "TransferFailed")).hasSize(1);
        assertThat(outboxRows(id, BLOCKED_EVENT)).isEmpty();
    }

    @Test
    @DisplayName("A repeated flag writes no second TransferBlocked row")
    void aRepeatedFlagWritesNoSecondRow() {
        UUID id = screening(Instant.now().plusSeconds(600));
        ScreeningResult result = flagged(id);
        writer.applyScreeningFlaggedOrSkip(result);

        assertThat(writer.applyScreeningFlaggedOrSkip(result)).isEqualTo(FlagOutcome.SKIPPED);

        assertOneBlockedRowFor(id);
    }

    @Test
    @DisplayName("A late flag for a transfer no longer in screening writes no TransferBlocked row")
    void aLateFlagWritesNoRow() {
        UUID id = initiated();

        assertThat(writer.applyScreeningFlaggedOrSkip(flagged(id))).isEqualTo(FlagOutcome.SKIPPED);

        assertThat(statusOf(id)).isEqualTo(TransferStatus.INITIATED);
        assertThat(outboxRows(id, BLOCKED_EVENT)).isEmpty();
    }

    @Test
    @DisplayName("A rolled back block leaves neither the status change nor the row")
    void aRolledBackBlockLeavesNothing() {
        UUID id = screening(Instant.now().plusSeconds(600));
        ScreeningResult result = flagged(id);
        doThrow(new IllegalStateException("outbox down"))
                .when(outgoingTransferEventPublishing)
                .enqueue(argThat(event -> event instanceof OutgoingTransferEvent.TransferBlocked));

        try {
            assertThatThrownBy(() -> writer.applyScreeningFlaggedOrSkip(result))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage("outbox down");
        } finally {
            reset(outgoingTransferEventPublishing);
        }

        assertThat(statusOf(id)).isEqualTo(TransferStatus.SCREENING);
        assertThat(outboxRows(id, BLOCKED_EVENT)).isEmpty();
        assertThat(jdbc.queryForObject(
                        "select count(*) from processed_events where event_id = ?", Integer.class, result.eventId()))
                .isZero();
    }

    static class ReservingLedgerFundsPort implements LedgerFundsPort {

        private volatile Instant expiresAt = Instant.now().plusSeconds(600);

        void willReserveUntil(Instant expiresAt) {
            this.expiresAt = expiresAt;
        }

        @Override
        public TransferReservationResult reserveFunds(
                String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
            return new TransferReservationResult.Ok(UUID.randomUUID(), expiresAt);
        }

        @Override
        public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {}

        @Override
        public void releaseReservation(String transferId, UUID reservationId) {}
    }

    @TestConfiguration
    static class ReservingLedgerConfig {
        @Bean
        @Primary
        ReservingLedgerFundsPort reservingLedgerFundsPort() {
            return new ReservingLedgerFundsPort();
        }
    }
}
