package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep.Rejection;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepName;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransferSagaStepMapperTest {

    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00Z");
    private static final BigDecimal SCORE = new BigDecimal("0.9000");
    private static final List<String> REASONS = List.of("VELOCITY", "NEW_RECIPIENT");
    private static final Rejection REJECTION = new Rejection("NOT_FOUND", "no matching reservation");
    private static final String REJECTION_JSON =
            "{\"ledgerStatus\":\"NOT_FOUND\",\"message\":\"no matching reservation\"}";
    private static final String CLEARED_JSON =
            "{\"decision\":\"CLEARED\",\"score\":0.9000,\"reasons\":[\"VELOCITY\",\"NEW_RECIPIENT\"]}";
    private static final String FLAGGED_JSON =
            "{\"decision\":\"FLAGGED\",\"score\":0.9000,\"reasons\":[\"VELOCITY\",\"NEW_RECIPIENT\"]}";

    private final TransferSagaStepMapper mapper =
            new TransferSagaStepMapper(JsonMapper.builder().build());

    static Stream<Arguments> kinds() {
        return Stream.of(
                Arguments.argumentSet(
                        "Reserve.Reserved",
                        new TransferSagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                        TransferSagaStepName.RESERVE,
                        TransferSagaStepOutcome.OK,
                        null,
                        null),
                Arguments.argumentSet(
                        "Reserve.Rejected",
                        new TransferSagaStep.Reserve.Rejected(TRANSFER_ID, AT, REJECTION),
                        TransferSagaStepName.RESERVE,
                        TransferSagaStepOutcome.FAILED,
                        REJECTION_JSON,
                        null),
                Arguments.argumentSet(
                        "Reserve.Rejected without a rejection",
                        new TransferSagaStep.Reserve.Rejected(TRANSFER_ID, AT, null),
                        TransferSagaStepName.RESERVE,
                        TransferSagaStepOutcome.FAILED,
                        null,
                        null),
                Arguments.argumentSet(
                        "Reserve.Rejected whose rejection has no message",
                        new TransferSagaStep.Reserve.Rejected(TRANSFER_ID, AT, new Rejection("UNAVAILABLE", null)),
                        TransferSagaStepName.RESERVE,
                        TransferSagaStepOutcome.FAILED,
                        "{\"ledgerStatus\":\"UNAVAILABLE\",\"message\":null}",
                        null),
                Arguments.argumentSet(
                        "Screen.Opened",
                        new TransferSagaStep.Screen.Opened(TRANSFER_ID, AT, DEADLINE),
                        TransferSagaStepName.SCREEN,
                        TransferSagaStepOutcome.RETRY,
                        null,
                        DEADLINE),
                Arguments.argumentSet(
                        "Screen.Cleared",
                        new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, REASONS),
                        TransferSagaStepName.SCREEN,
                        TransferSagaStepOutcome.OK,
                        CLEARED_JSON,
                        null),
                Arguments.argumentSet(
                        "Screen.FlaggedTooLate",
                        new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, REASONS),
                        TransferSagaStepName.SCREEN,
                        TransferSagaStepOutcome.FAILED,
                        FLAGGED_JSON,
                        null),
                Arguments.argumentSet(
                        "Confirm.Opened",
                        new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, REASONS),
                        TransferSagaStepName.CONFIRM,
                        TransferSagaStepOutcome.RETRY,
                        FLAGGED_JSON,
                        DEADLINE),
                Arguments.argumentSet(
                        "Confirm.Confirmed",
                        new TransferSagaStep.Confirm.Confirmed(TRANSFER_ID, AT),
                        TransferSagaStepName.CONFIRM,
                        TransferSagaStepOutcome.OK,
                        "{\"verification\":\"SENDER_CONFIRMED\"}",
                        null),
                Arguments.argumentSet(
                        "Post.Posted",
                        new TransferSagaStep.Post.Posted(TRANSFER_ID, AT),
                        TransferSagaStepName.POST,
                        TransferSagaStepOutcome.OK,
                        null,
                        null),
                Arguments.argumentSet(
                        "Post.Rejected",
                        new TransferSagaStep.Post.Rejected(TRANSFER_ID, AT, REJECTION),
                        TransferSagaStepName.POST,
                        TransferSagaStepOutcome.FAILED,
                        REJECTION_JSON,
                        null),
                Arguments.argumentSet(
                        "Release.Pending",
                        new TransferSagaStep.Release.Pending(TRANSFER_ID, AT),
                        TransferSagaStepName.RELEASE,
                        TransferSagaStepOutcome.RETRY,
                        null,
                        null),
                Arguments.argumentSet(
                        "Release.Released",
                        new TransferSagaStep.Release.Released(TRANSFER_ID, AT),
                        TransferSagaStepName.RELEASE,
                        TransferSagaStepOutcome.COMPENSATED,
                        null,
                        null),
                Arguments.argumentSet(
                        "Release.Rejected",
                        new TransferSagaStep.Release.Rejected(TRANSFER_ID, AT, REJECTION),
                        TransferSagaStepName.RELEASE,
                        TransferSagaStepOutcome.FAILED,
                        REJECTION_JSON,
                        null));
    }

    @ParameterizedTest
    @MethodSource("kinds")
    void aStepIsWrittenUnderItsStepOutcomeDetailAndDeadline(
            TransferSagaStep step,
            TransferSagaStepName name,
            TransferSagaStepOutcome outcome,
            String detail,
            Instant deadline) {
        TransferSagaStepEntity entity = mapper.transferSagaStepEntityFromTransferSagaStep(step);

        assertThat(entity.getTransferId()).isEqualTo(TRANSFER_ID);
        assertThat(entity.getAt()).isEqualTo(AT);
        assertThat(entity.getStep()).isEqualTo(name);
        assertThat(entity.getOutcome()).isEqualTo(outcome);
        assertThat(entity.getDetail()).isEqualTo(detail);
        assertThat(entity.getDeadline()).isEqualTo(deadline);
    }

    @ParameterizedTest
    @MethodSource("kinds")
    void anEntityIsReadBackAsTheStepItWasWrittenFrom(
            TransferSagaStep step,
            TransferSagaStepName name,
            TransferSagaStepOutcome outcome,
            String detail,
            Instant deadline) {
        TransferSagaStepEntity entity = new TransferSagaStepEntity(TRANSFER_ID, AT, name, outcome, detail, deadline);

        assertThat(mapper.transferSagaStepFromTransferSagaStepEntity(entity)).isEqualTo(step);
    }

    @ParameterizedTest
    @MethodSource("pairsWithoutAKind")
    void anEntityWhosePairIsNoKindIsRefused(TransferSagaStepName name, TransferSagaStepOutcome outcome) {
        TransferSagaStepEntity entity = new TransferSagaStepEntity(TRANSFER_ID, AT, name, outcome, null, null);

        assertThatThrownBy(() -> mapper.transferSagaStepFromTransferSagaStepEntity(entity))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("no saga step kind for " + name + "/" + outcome);
    }

    static Stream<Arguments> pairsWithoutAKind() {
        return Stream.of(
                Arguments.of(TransferSagaStepName.RESERVE, TransferSagaStepOutcome.RETRY),
                Arguments.of(TransferSagaStepName.RESERVE, TransferSagaStepOutcome.COMPENSATED),
                Arguments.of(TransferSagaStepName.SCREEN, TransferSagaStepOutcome.COMPENSATED),
                Arguments.of(TransferSagaStepName.CONFIRM, TransferSagaStepOutcome.FAILED),
                Arguments.of(TransferSagaStepName.CONFIRM, TransferSagaStepOutcome.COMPENSATED),
                Arguments.of(TransferSagaStepName.POST, TransferSagaStepOutcome.RETRY),
                Arguments.of(TransferSagaStepName.POST, TransferSagaStepOutcome.COMPENSATED),
                Arguments.of(TransferSagaStepName.RELEASE, TransferSagaStepOutcome.OK));
    }

    @ParameterizedTest
    @MethodSource("entitiesMissingWhatTheirKindNeeds")
    void anEntityMissingWhatItsKindNeedsIsRefused(
            TransferSagaStepName name,
            TransferSagaStepOutcome outcome,
            String detail,
            Instant deadline,
            String missing) {
        TransferSagaStepEntity entity = new TransferSagaStepEntity(TRANSFER_ID, AT, name, outcome, detail, deadline);

        assertThatThrownBy(() -> mapper.transferSagaStepFromTransferSagaStepEntity(entity))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("saga step " + name + "/" + outcome + " of transfer " + TRANSFER_ID + " has no " + missing);
    }

    static Stream<Arguments> entitiesMissingWhatTheirKindNeeds() {
        return Stream.of(
                Arguments.of(TransferSagaStepName.SCREEN, TransferSagaStepOutcome.OK, null, null, "detail"),
                Arguments.of(TransferSagaStepName.SCREEN, TransferSagaStepOutcome.FAILED, null, null, "detail"),
                Arguments.of(TransferSagaStepName.CONFIRM, TransferSagaStepOutcome.RETRY, null, DEADLINE, "detail"),
                Arguments.of(TransferSagaStepName.POST, TransferSagaStepOutcome.FAILED, null, null, "detail"),
                Arguments.of(TransferSagaStepName.RELEASE, TransferSagaStepOutcome.FAILED, null, null, "detail"));
    }

    @Test
    void aWaitEntityWithoutItsDeadlineIsRefusedByTheStepItBuilds() {
        TransferSagaStepEntity entity = new TransferSagaStepEntity(
                TRANSFER_ID, AT, TransferSagaStepName.SCREEN, TransferSagaStepOutcome.RETRY, null, null);

        assertThatThrownBy(() -> mapper.transferSagaStepFromTransferSagaStepEntity(entity))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("deadline");
    }
}
