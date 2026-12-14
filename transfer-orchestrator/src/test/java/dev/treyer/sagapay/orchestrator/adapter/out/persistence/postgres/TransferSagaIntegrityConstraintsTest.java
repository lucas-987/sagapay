package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepName;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every enum value is written here: a value added without its migration would otherwise only
 * fail at runtime. */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class TransferSagaIntegrityConstraintsTest {

    @Autowired
    private JdbcTemplate jdbc;

    private UUID newTransfer() {
        UUID id = UUID.randomUUID();
        jdbc.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency)
                values (?, ?, ?, ?, ?, ?, 25, 'EUR')
                """, id, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        return id;
    }

    private void insertStep(String step, String outcome) {
        insertStep(newTransfer(), step, outcome);
    }

    private void insertStep(UUID transferId, String step, String outcome) {
        jdbc.update("insert into saga_steps (transfer_id, step, outcome) values (?, ?, ?)", transferId, step, outcome);
    }

    private void setFailureReason(String reason) {
        jdbc.update("update transfers set failure_reason = ? where id = ?", reason, newTransfer());
    }

    @Test
    void anOutboxRowWithoutAPartitionKeyIsRefused() {
        assertThatThrownBy(() -> jdbc.update(
                        "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload)"
                                + " values (?, 'Transfer', ?, '', 'TransferInitiated', '{}'::jsonb)",
                        UUID.randomUUID(),
                        UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("chk_outbox_partition_key");
    }

    @ParameterizedTest
    @EnumSource(TransferSagaStepName.class)
    void everyStepNameIsAccepted(TransferSagaStepName step) {
        assertThatCode(() -> insertStep(step.name(), "OK")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @EnumSource(TransferSagaStepOutcome.class)
    void everyOutcomeIsAccepted(TransferSagaStepOutcome outcome) {
        assertThatCode(() -> insertStep("POST", outcome.name())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @EnumSource(TransferFailureReason.class)
    void everyFailureReasonIsAccepted(TransferFailureReason reason) {
        assertThatCode(() -> setFailureReason(reason.name())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @EnumSource(
            value = TransferSagaStepName.class,
            names = {"SCREEN", "CONFIRM", "RELEASE"})
    void aSecondOpenWaitOfTheSameKindIsRefused(TransferSagaStepName step) {
        UUID transferId = newTransfer();
        insertStep(transferId, step.name(), "RETRY");

        assertThatThrownBy(() -> insertStep(transferId, step.name(), "RETRY"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("uq_saga_steps_open_wait");
    }

    @Test
    void anOpenWaitIsAllowedAfterTheSameStepSucceeded() {
        UUID transferId = newTransfer();
        insertStep(transferId, "SCREEN", "OK");

        assertThatCode(() -> insertStep(transferId, "SCREEN", "RETRY")).doesNotThrowAnyException();
    }

    @Test
    void openWaitsOfDifferentKindsCoexist() {
        UUID transferId = newTransfer();
        insertStep(transferId, "SCREEN", "RETRY");

        assertThatCode(() -> insertStep(transferId, "CONFIRM", "RETRY")).doesNotThrowAnyException();
    }

    @Test
    void theSameOpenWaitIsAllowedOnAnotherTransfer() {
        insertStep(newTransfer(), "CONFIRM", "RETRY");

        assertThatCode(() -> insertStep(newTransfer(), "CONFIRM", "RETRY")).doesNotThrowAnyException();
    }

    @Test
    void anUnknownStepIsRefused() {
        assertThatThrownBy(() -> insertStep("REFUND", "OK")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anUnknownOutcomeIsRefused() {
        assertThatThrownBy(() -> insertStep("POST", "MAYBE")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anUnknownFailureReasonIsRefused() {
        assertThatThrownBy(() -> setFailureReason("BECAUSE")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.0001", "1.0001"})
    void aFraudScoreOutOfRangeIsRefused(String score) {
        assertThatThrownBy(() -> jdbc.update(
                        "update transfers set fraud_score = ? where id = ?", new BigDecimal(score), newTransfer()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1"})
    void theBoundsOfTheFraudScoreAreAccepted(String score) {
        assertThatCode(() -> jdbc.update(
                        "update transfers set fraud_score = ? where id = ?", new BigDecimal(score), newTransfer()))
                .doesNotThrowAnyException();
    }
}
