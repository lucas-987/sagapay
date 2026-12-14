package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep.Rejection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class TransferSagaStepPostgresAdapterTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.123456Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00.654321Z");
    private static final BigDecimal SCORE = new BigDecimal("0.9000");
    private static final List<String> REASONS = List.of("VELOCITY", "NEW_RECIPIENT");
    private static final Rejection REJECTION = new Rejection("NOT_FOUND", "no matching reservation");

    @Autowired
    private TransferSagaStepJpaRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TestEntityManager entityManager;

    private TransferSagaStepPostgresAdapter adapter() {
        return new TransferSagaStepPostgresAdapter(
                repository, new TransferSagaStepMapper(JsonMapper.builder().build()));
    }

    private UUID newTransfer() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("10.0000"),
                "EUR");
        return id;
    }

    static Stream<Arguments> kinds() {
        return Stream.of(
                Arguments.argumentSet("Reserve.Reserved", (StepOf) id -> new TransferSagaStep.Reserve.Reserved(id, AT)),
                Arguments.argumentSet(
                        "Reserve.Rejected", (StepOf) id -> new TransferSagaStep.Reserve.Rejected(id, AT, REJECTION)),
                Arguments.argumentSet("Reserve.Rejected without a rejection", (StepOf)
                        id -> new TransferSagaStep.Reserve.Rejected(id, AT, null)),
                Arguments.argumentSet(
                        "Screen.Opened", (StepOf) id -> new TransferSagaStep.Screen.Opened(id, AT, DEADLINE)),
                Arguments.argumentSet(
                        "Screen.Cleared", (StepOf) id -> new TransferSagaStep.Screen.Cleared(id, AT, SCORE, REASONS)),
                Arguments.argumentSet("Screen.FlaggedTooLate", (StepOf)
                        id -> new TransferSagaStep.Screen.FlaggedTooLate(id, AT, SCORE, REASONS)),
                Arguments.argumentSet("Confirm.Opened", (StepOf)
                        id -> new TransferSagaStep.Confirm.Opened(id, AT, DEADLINE, SCORE, REASONS)),
                Arguments.argumentSet(
                        "Confirm.Confirmed", (StepOf) id -> new TransferSagaStep.Confirm.Confirmed(id, AT)),
                Arguments.argumentSet("Post.Posted", (StepOf) id -> new TransferSagaStep.Post.Posted(id, AT)),
                Arguments.argumentSet(
                        "Post.Rejected", (StepOf) id -> new TransferSagaStep.Post.Rejected(id, AT, REJECTION)),
                Arguments.argumentSet("Release.Pending", (StepOf) id -> new TransferSagaStep.Release.Pending(id, AT)),
                Arguments.argumentSet("Release.Released", (StepOf) id -> new TransferSagaStep.Release.Released(id, AT)),
                Arguments.argumentSet(
                        "Release.Rejected", (StepOf) id -> new TransferSagaStep.Release.Rejected(id, AT, REJECTION)));
    }

    interface StepOf {
        TransferSagaStep forTransfer(UUID transferId);
    }

    @ParameterizedTest
    @MethodSource("kinds")
    void eachKindOfStepRoundTripsThroughTheTable(StepOf kind) {
        UUID transferId = newTransfer();
        TransferSagaStep step = kind.forTransfer(transferId);

        adapter().save(step);
        entityManager.flush();
        entityManager.clear();

        assertThat(adapter().listStepsOfTransfer(transferId)).containsExactly(step);
    }

    @Test
    void aConfirmationIsStoredUnderTheConfirmStepWithItsDeadline() {
        UUID transferId = newTransfer();

        adapter().save(new TransferSagaStep.Confirm.Opened(transferId, AT, DEADLINE, SCORE, REASONS));
        entityManager.flush();

        assertThat(jdbcTemplate.queryForList(
                        "select step || '/' || outcome from saga_steps where transfer_id = ?",
                        String.class,
                        transferId))
                .containsExactly("CONFIRM/RETRY");
        assertThat(jdbcTemplate
                        .queryForObject(
                                "select deadline from saga_steps where transfer_id = ?",
                                java.sql.Timestamp.class,
                                transferId)
                        .toInstant())
                .isEqualTo(DEADLINE);
    }

    @Test
    void theStepsOfATransferAreReadByTimeThenWriteOrderAndNoOtherTransfersAreMixedIn() {
        UUID transferId = newTransfer();
        UUID other = newTransfer();
        adapter().save(new TransferSagaStep.Reserve.Reserved(transferId, AT));
        adapter().save(new TransferSagaStep.Reserve.Reserved(other, AT));
        adapter().save(new TransferSagaStep.Screen.Opened(transferId, AT, DEADLINE));
        adapter().save(new TransferSagaStep.Screen.Cleared(transferId, AT, SCORE, REASONS));
        adapter().save(new TransferSagaStep.Release.Pending(transferId, AT.minusSeconds(1)));
        entityManager.flush();
        entityManager.clear();

        assertThat(adapter().listStepsOfTransfer(transferId))
                .containsExactly(
                        new TransferSagaStep.Release.Pending(transferId, AT.minusSeconds(1)),
                        new TransferSagaStep.Reserve.Reserved(transferId, AT),
                        new TransferSagaStep.Screen.Opened(transferId, AT, DEADLINE),
                        new TransferSagaStep.Screen.Cleared(transferId, AT, SCORE, REASONS));
    }

    @Test
    void aSecondConfirmationWaitOfOneTransferIsRefusedByTheDatabase() {
        UUID transferId = newTransfer();
        adapter().save(new TransferSagaStep.Confirm.Opened(transferId, AT, DEADLINE, SCORE, REASONS));

        assertThatThrownBy(() -> adapter()
                        .save(new TransferSagaStep.Confirm.Opened(
                                transferId, AT, DEADLINE.plusSeconds(1), SCORE, REASONS)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("uq_saga_steps_open_wait");
    }
}
