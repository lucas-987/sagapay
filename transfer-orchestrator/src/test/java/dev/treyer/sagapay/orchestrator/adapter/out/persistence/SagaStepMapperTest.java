package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import dev.treyer.sagapay.orchestrator.domain.SagaStep;
import dev.treyer.sagapay.orchestrator.domain.SagaStep.Rejection;
import dev.treyer.sagapay.orchestrator.domain.SagaStepName;
import dev.treyer.sagapay.orchestrator.domain.SagaStepOutcome;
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

class SagaStepMapperTest {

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

    private final SagaStepMapper mapper =
            new SagaStepMapper(JsonMapper.builder().build());

    static Stream<Arguments> kinds() {
        return Stream.of(
                Arguments.argumentSet(
                        "Reserve.Reserved",
                        new SagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                        SagaStepName.RESERVE,
                        SagaStepOutcome.OK,
                        null,
                        null),
                Arguments.argumentSet(
                        "Reserve.Rejected",
                        new SagaStep.Reserve.Rejected(TRANSFER_ID, AT, REJECTION),
                        SagaStepName.RESERVE,
                        SagaStepOutcome.FAILED,
                        REJECTION_JSON,
                        null),
                Arguments.argumentSet(
                        "Reserve.Rejected without a rejection",
                        new SagaStep.Reserve.Rejected(TRANSFER_ID, AT, null),
                        SagaStepName.RESERVE,
                        SagaStepOutcome.FAILED,
                        null,
                        null),
                Arguments.argumentSet(
                        "Reserve.Rejected whose rejection has no message",
                        new SagaStep.Reserve.Rejected(TRANSFER_ID, AT, new Rejection("UNAVAILABLE", null)),
                        SagaStepName.RESERVE,
                        SagaStepOutcome.FAILED,
                        "{\"ledgerStatus\":\"UNAVAILABLE\",\"message\":null}",
                        null),
                Arguments.argumentSet(
                        "Screen.Opened",
                        new SagaStep.Screen.Opened(TRANSFER_ID, AT, DEADLINE),
                        SagaStepName.SCREEN,
                        SagaStepOutcome.RETRY,
                        null,
                        DEADLINE),
                Arguments.argumentSet(
                        "Screen.Cleared",
                        new SagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, REASONS),
                        SagaStepName.SCREEN,
                        SagaStepOutcome.OK,
                        CLEARED_JSON,
                        null),
                Arguments.argumentSet(
                        "Screen.FlaggedTooLate",
                        new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, REASONS),
                        SagaStepName.SCREEN,
                        SagaStepOutcome.FAILED,
                        FLAGGED_JSON,
                        null),
                Arguments.argumentSet(
                        "Confirm.Opened",
                        new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, REASONS),
                        SagaStepName.CONFIRM,
                        SagaStepOutcome.RETRY,
                        FLAGGED_JSON,
                        DEADLINE),
                Arguments.argumentSet(
                        "Confirm.Confirmed",
                        new SagaStep.Confirm.Confirmed(TRANSFER_ID, AT),
                        SagaStepName.CONFIRM,
                        SagaStepOutcome.OK,
                        "{\"verification\":\"SENDER_CONFIRMED\"}",
                        null),
                Arguments.argumentSet(
                        "Post.Posted",
                        new SagaStep.Post.Posted(TRANSFER_ID, AT),
                        SagaStepName.POST,
                        SagaStepOutcome.OK,
                        null,
                        null),
                Arguments.argumentSet(
                        "Post.Rejected",
                        new SagaStep.Post.Rejected(TRANSFER_ID, AT, REJECTION),
                        SagaStepName.POST,
                        SagaStepOutcome.FAILED,
                        REJECTION_JSON,
                        null),
                Arguments.argumentSet(
                        "Release.Pending",
                        new SagaStep.Release.Pending(TRANSFER_ID, AT),
                        SagaStepName.RELEASE,
                        SagaStepOutcome.RETRY,
                        null,
                        null),
                Arguments.argumentSet(
                        "Release.Released",
                        new SagaStep.Release.Released(TRANSFER_ID, AT),
                        SagaStepName.RELEASE,
                        SagaStepOutcome.COMPENSATED,
                        null,
                        null),
                Arguments.argumentSet(
                        "Release.Rejected",
                        new SagaStep.Release.Rejected(TRANSFER_ID, AT, REJECTION),
                        SagaStepName.RELEASE,
                        SagaStepOutcome.FAILED,
                        REJECTION_JSON,
                        null));
    }

    @ParameterizedTest
    @MethodSource("kinds")
    void aStepIsWrittenUnderItsStepOutcomeDetailAndDeadline(
            SagaStep step, SagaStepName name, SagaStepOutcome outcome, String detail, Instant deadline) {
        SagaStepEntity entity = mapper.sagaStepEntityFromSagaStep(step);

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
            SagaStep step, SagaStepName name, SagaStepOutcome outcome, String detail, Instant deadline) {
        SagaStepEntity entity = new SagaStepEntity(TRANSFER_ID, AT, name, outcome, detail, deadline);

        assertThat(mapper.sagaStepFromSagaStepEntity(entity)).isEqualTo(step);
    }

    @ParameterizedTest
    @MethodSource("pairsWithoutAKind")
    void anEntityWhosePairIsNoKindIsRefused(SagaStepName name, SagaStepOutcome outcome) {
        SagaStepEntity entity = new SagaStepEntity(TRANSFER_ID, AT, name, outcome, null, null);

        assertThatThrownBy(() -> mapper.sagaStepFromSagaStepEntity(entity))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("no saga step kind for " + name + "/" + outcome);
    }

    static Stream<Arguments> pairsWithoutAKind() {
        return Stream.of(
                Arguments.of(SagaStepName.RESERVE, SagaStepOutcome.RETRY),
                Arguments.of(SagaStepName.RESERVE, SagaStepOutcome.COMPENSATED),
                Arguments.of(SagaStepName.SCREEN, SagaStepOutcome.COMPENSATED),
                Arguments.of(SagaStepName.CONFIRM, SagaStepOutcome.FAILED),
                Arguments.of(SagaStepName.CONFIRM, SagaStepOutcome.COMPENSATED),
                Arguments.of(SagaStepName.POST, SagaStepOutcome.RETRY),
                Arguments.of(SagaStepName.POST, SagaStepOutcome.COMPENSATED),
                Arguments.of(SagaStepName.RELEASE, SagaStepOutcome.OK));
    }

    @ParameterizedTest
    @MethodSource("entitiesMissingWhatTheirKindNeeds")
    void anEntityMissingWhatItsKindNeedsIsRefused(
            SagaStepName name, SagaStepOutcome outcome, String detail, Instant deadline, String missing) {
        SagaStepEntity entity = new SagaStepEntity(TRANSFER_ID, AT, name, outcome, detail, deadline);

        assertThatThrownBy(() -> mapper.sagaStepFromSagaStepEntity(entity))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("saga step " + name + "/" + outcome + " of transfer " + TRANSFER_ID + " has no " + missing);
    }

    static Stream<Arguments> entitiesMissingWhatTheirKindNeeds() {
        return Stream.of(
                Arguments.of(SagaStepName.SCREEN, SagaStepOutcome.OK, null, null, "detail"),
                Arguments.of(SagaStepName.SCREEN, SagaStepOutcome.FAILED, null, null, "detail"),
                Arguments.of(SagaStepName.CONFIRM, SagaStepOutcome.RETRY, null, DEADLINE, "detail"),
                Arguments.of(SagaStepName.POST, SagaStepOutcome.FAILED, null, null, "detail"),
                Arguments.of(SagaStepName.RELEASE, SagaStepOutcome.FAILED, null, null, "detail"));
    }

    @Test
    void aWaitEntityWithoutItsDeadlineIsRefusedByTheStepItBuilds() {
        SagaStepEntity entity =
                new SagaStepEntity(TRANSFER_ID, AT, SagaStepName.SCREEN, SagaStepOutcome.RETRY, null, null);

        assertThatThrownBy(() -> mapper.sagaStepFromSagaStepEntity(entity))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("deadline");
    }
}
