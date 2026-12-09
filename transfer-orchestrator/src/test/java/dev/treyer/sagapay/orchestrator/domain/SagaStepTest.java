package dev.treyer.sagapay.orchestrator.domain;

import dev.treyer.sagapay.orchestrator.domain.SagaStep.Rejection;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SagaStepTest {

    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00Z");
    private static final BigDecimal SCORE = new BigDecimal("0.9000");
    private static final List<String> REASONS = List.of("VELOCITY");
    private static final Rejection REJECTION = new Rejection("NOT_FOUND", "no matching reservation");

    static Stream<Arguments> kinds() {
        return Stream.of(
                Arguments.argumentSet(
                        "Reserve.Reserved",
                        new SagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                        SagaStepName.RESERVE,
                        SagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Reserve.Rejected",
                        new SagaStep.Reserve.Rejected(TRANSFER_ID, AT, REJECTION),
                        SagaStepName.RESERVE,
                        SagaStepOutcome.FAILED),
                Arguments.argumentSet(
                        "Screen.Opened",
                        new SagaStep.Screen.Opened(TRANSFER_ID, AT, DEADLINE),
                        SagaStepName.SCREEN,
                        SagaStepOutcome.RETRY),
                Arguments.argumentSet(
                        "Screen.Cleared",
                        new SagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, REASONS),
                        SagaStepName.SCREEN,
                        SagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Screen.FlaggedTooLate",
                        new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, REASONS),
                        SagaStepName.SCREEN,
                        SagaStepOutcome.FAILED),
                Arguments.argumentSet(
                        "Confirm.Opened",
                        new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, REASONS),
                        SagaStepName.CONFIRM,
                        SagaStepOutcome.RETRY),
                Arguments.argumentSet(
                        "Confirm.Confirmed",
                        new SagaStep.Confirm.Confirmed(TRANSFER_ID, AT),
                        SagaStepName.CONFIRM,
                        SagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Post.Posted",
                        new SagaStep.Post.Posted(TRANSFER_ID, AT),
                        SagaStepName.POST,
                        SagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Post.Rejected",
                        new SagaStep.Post.Rejected(TRANSFER_ID, AT, REJECTION),
                        SagaStepName.POST,
                        SagaStepOutcome.FAILED),
                Arguments.argumentSet(
                        "Release.Pending",
                        new SagaStep.Release.Pending(TRANSFER_ID, AT),
                        SagaStepName.RELEASE,
                        SagaStepOutcome.RETRY),
                Arguments.argumentSet(
                        "Release.Released",
                        new SagaStep.Release.Released(TRANSFER_ID, AT),
                        SagaStepName.RELEASE,
                        SagaStepOutcome.COMPENSATED),
                Arguments.argumentSet(
                        "Release.Rejected",
                        new SagaStep.Release.Rejected(TRANSFER_ID, AT, REJECTION),
                        SagaStepName.RELEASE,
                        SagaStepOutcome.FAILED));
    }

    @ParameterizedTest
    @MethodSource("kinds")
    void eachKindHasItsStepAndOutcomeAndKeepsItsTransferAndInstant(
            SagaStep step, SagaStepName name, SagaStepOutcome outcome) {
        assertThat(step.step()).isEqualTo(name);
        assertThat(step.outcome()).isEqualTo(outcome);
        assertThat(step.transferId()).isEqualTo(TRANSFER_ID);
        assertThat(step.at()).isEqualTo(AT);
    }

    static Stream<Arguments> missingFields() {
        return Stream.of(
                missing(
                        "Reserve.Reserved without its transfer",
                        () -> new SagaStep.Reserve.Reserved(null, AT),
                        "transferId"),
                missing(
                        "Reserve.Reserved without its instant",
                        () -> new SagaStep.Reserve.Reserved(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Reserve.Rejected without its transfer",
                        () -> new SagaStep.Reserve.Rejected(null, AT, REJECTION),
                        "transferId"),
                missing(
                        "Reserve.Rejected without its instant",
                        () -> new SagaStep.Reserve.Rejected(TRANSFER_ID, null, REJECTION),
                        "at"),
                missing(
                        "Screen.Opened without its transfer",
                        () -> new SagaStep.Screen.Opened(null, AT, DEADLINE),
                        "transferId"),
                missing(
                        "Screen.Opened without its deadline",
                        () -> new SagaStep.Screen.Opened(TRANSFER_ID, AT, null),
                        "deadline"),
                missing(
                        "Screen.Opened without its instant",
                        () -> new SagaStep.Screen.Opened(TRANSFER_ID, null, DEADLINE),
                        "at"),
                missing(
                        "Screen.Cleared without its transfer",
                        () -> new SagaStep.Screen.Cleared(null, AT, SCORE, REASONS),
                        "transferId"),
                missing(
                        "Screen.Cleared without its score",
                        () -> new SagaStep.Screen.Cleared(TRANSFER_ID, AT, null, REASONS),
                        "score"),
                missing(
                        "Screen.Cleared without its reasons",
                        () -> new SagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, null),
                        "reasons"),
                missing(
                        "Screen.Cleared without its instant",
                        () -> new SagaStep.Screen.Cleared(TRANSFER_ID, null, SCORE, REASONS),
                        "at"),
                missing(
                        "Screen.FlaggedTooLate without its transfer",
                        () -> new SagaStep.Screen.FlaggedTooLate(null, AT, SCORE, REASONS),
                        "transferId"),
                missing(
                        "Screen.FlaggedTooLate without its score",
                        () -> new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, null, REASONS),
                        "score"),
                missing(
                        "Screen.FlaggedTooLate without its reasons",
                        () -> new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, null),
                        "reasons"),
                missing(
                        "Screen.FlaggedTooLate without its instant",
                        () -> new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, null, SCORE, REASONS),
                        "at"),
                missing(
                        "Confirm.Opened without its transfer",
                        () -> new SagaStep.Confirm.Opened(null, AT, DEADLINE, SCORE, REASONS),
                        "transferId"),
                missing(
                        "Confirm.Opened without its deadline",
                        () -> new SagaStep.Confirm.Opened(TRANSFER_ID, AT, null, SCORE, REASONS),
                        "deadline"),
                missing(
                        "Confirm.Opened without its score",
                        () -> new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, null, REASONS),
                        "score"),
                missing(
                        "Confirm.Opened without its reasons",
                        () -> new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, null),
                        "reasons"),
                missing(
                        "Confirm.Opened without its instant",
                        () -> new SagaStep.Confirm.Opened(TRANSFER_ID, null, DEADLINE, SCORE, REASONS),
                        "at"),
                missing(
                        "Confirm.Confirmed without its transfer",
                        () -> new SagaStep.Confirm.Confirmed(null, AT),
                        "transferId"),
                missing(
                        "Confirm.Confirmed without its instant",
                        () -> new SagaStep.Confirm.Confirmed(TRANSFER_ID, null),
                        "at"),
                missing("Post.Posted without its transfer", () -> new SagaStep.Post.Posted(null, AT), "transferId"),
                missing("Post.Posted without its instant", () -> new SagaStep.Post.Posted(TRANSFER_ID, null), "at"),
                missing(
                        "Post.Rejected without its transfer",
                        () -> new SagaStep.Post.Rejected(null, AT, REJECTION),
                        "transferId"),
                missing(
                        "Post.Rejected without its rejection",
                        () -> new SagaStep.Post.Rejected(TRANSFER_ID, AT, null),
                        "rejection"),
                missing(
                        "Post.Rejected without its instant",
                        () -> new SagaStep.Post.Rejected(TRANSFER_ID, null, REJECTION),
                        "at"),
                missing(
                        "Release.Pending without its transfer",
                        () -> new SagaStep.Release.Pending(null, AT),
                        "transferId"),
                missing(
                        "Release.Pending without its instant",
                        () -> new SagaStep.Release.Pending(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Release.Released without its transfer",
                        () -> new SagaStep.Release.Released(null, AT),
                        "transferId"),
                missing(
                        "Release.Released without its instant",
                        () -> new SagaStep.Release.Released(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Release.Rejected without its transfer",
                        () -> new SagaStep.Release.Rejected(null, AT, REJECTION),
                        "transferId"),
                missing(
                        "Release.Rejected without its rejection",
                        () -> new SagaStep.Release.Rejected(TRANSFER_ID, AT, null),
                        "rejection"),
                missing(
                        "Release.Rejected without its instant",
                        () -> new SagaStep.Release.Rejected(TRANSFER_ID, null, REJECTION),
                        "at"),
                missing("Rejection without its ledger status", () -> new Rejection(null, "message"), "ledgerStatus"));
    }

    private static Arguments missing(String name, ThrowingCallable construction, String field) {
        return Arguments.argumentSet(name, construction, field);
    }

    @ParameterizedTest
    @MethodSource("missingFields")
    void aStepRefusesAMissingField(ThrowingCallable construction, String field) {
        assertThatThrownBy(construction)
                .isInstanceOf(NullPointerException.class)
                .hasMessage(field);
    }

    @Test
    void aReservationRefusedForLackOfFundsCarriesNoRejection() {
        assertThat(new SagaStep.Reserve.Rejected(TRANSFER_ID, AT, null).rejection())
                .isNull();
    }

    @Test
    void aRejectionMayCarryNoMessage() {
        assertThat(new Rejection("UNAVAILABLE", null).message()).isNull();
    }

    @Test
    void aVerdictKeepsItsReasonsWhenTheListGivenChangesAfterwards() {
        List<String> given = new ArrayList<>(List.of("VELOCITY"));

        SagaStep cleared = new SagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, given);
        SagaStep flagged = new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, given);
        SagaStep opened = new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, given);
        given.add("NEW_RECIPIENT");

        assertThat(((SagaStep.Screen.Cleared) cleared).reasons()).containsExactly("VELOCITY");
        assertThat(((SagaStep.Screen.FlaggedTooLate) flagged).reasons()).containsExactly("VELOCITY");
        assertThat(((SagaStep.Confirm.Opened) opened).reasons()).containsExactly("VELOCITY");
    }

    @Test
    void aVerdictKeepsAReasonThatIsNull() {
        List<String> given = Arrays.asList("VELOCITY", null);

        assertThat(new SagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, given).reasons())
                .containsExactly("VELOCITY", null);
        assertThat(new SagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, given).reasons())
                .containsExactly("VELOCITY", null);
        assertThat(new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, given).reasons())
                .containsExactly("VELOCITY", null);
    }

    @Test
    void theConfirmationOpenedOfATransferIsFoundWhateverOtherStepsSurroundIt() {
        SagaStep.Confirm.Opened opened = new SagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, REASONS);
        List<SagaStep> steps = List.of(
                new SagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                new SagaStep.Screen.Opened(TRANSFER_ID, AT, Instant.parse("2026-12-01T09:00:00Z")),
                opened,
                new SagaStep.Confirm.Confirmed(TRANSFER_ID, AT),
                new SagaStep.Release.Pending(TRANSFER_ID, AT));

        assertThat(SagaStep.confirmationOpenedIn(steps)).isEqualTo(Optional.of(opened));
    }

    @Test
    void aTransferThatWasNeverAskedToConfirmHasNoConfirmationOpened() {
        List<SagaStep> steps = List.of(
                new SagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                new SagaStep.Screen.Opened(TRANSFER_ID, AT, DEADLINE),
                new SagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, REASONS));

        assertThat(SagaStep.confirmationOpenedIn(steps)).isEmpty();
    }
}
