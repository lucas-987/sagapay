package dev.treyer.sagapay.orchestrator.domain;

import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep.Rejection;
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

class TransferSagaStepTest {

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
                        new TransferSagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                        TransferSagaStepName.RESERVE,
                        TransferSagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Reserve.Rejected",
                        new TransferSagaStep.Reserve.Rejected(TRANSFER_ID, AT, REJECTION),
                        TransferSagaStepName.RESERVE,
                        TransferSagaStepOutcome.FAILED),
                Arguments.argumentSet(
                        "Screen.Opened",
                        new TransferSagaStep.Screen.Opened(TRANSFER_ID, AT, DEADLINE),
                        TransferSagaStepName.SCREEN,
                        TransferSagaStepOutcome.RETRY),
                Arguments.argumentSet(
                        "Screen.Cleared",
                        new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, REASONS),
                        TransferSagaStepName.SCREEN,
                        TransferSagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Screen.FlaggedTooLate",
                        new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, REASONS),
                        TransferSagaStepName.SCREEN,
                        TransferSagaStepOutcome.FAILED),
                Arguments.argumentSet(
                        "Confirm.Opened",
                        new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, REASONS),
                        TransferSagaStepName.CONFIRM,
                        TransferSagaStepOutcome.RETRY),
                Arguments.argumentSet(
                        "Confirm.Confirmed",
                        new TransferSagaStep.Confirm.Confirmed(TRANSFER_ID, AT),
                        TransferSagaStepName.CONFIRM,
                        TransferSagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Post.Posted",
                        new TransferSagaStep.Post.Posted(TRANSFER_ID, AT),
                        TransferSagaStepName.POST,
                        TransferSagaStepOutcome.OK),
                Arguments.argumentSet(
                        "Post.Rejected",
                        new TransferSagaStep.Post.Rejected(TRANSFER_ID, AT, REJECTION),
                        TransferSagaStepName.POST,
                        TransferSagaStepOutcome.FAILED),
                Arguments.argumentSet(
                        "Release.Pending",
                        new TransferSagaStep.Release.Pending(TRANSFER_ID, AT),
                        TransferSagaStepName.RELEASE,
                        TransferSagaStepOutcome.RETRY),
                Arguments.argumentSet(
                        "Release.Released",
                        new TransferSagaStep.Release.Released(TRANSFER_ID, AT),
                        TransferSagaStepName.RELEASE,
                        TransferSagaStepOutcome.COMPENSATED),
                Arguments.argumentSet(
                        "Release.Rejected",
                        new TransferSagaStep.Release.Rejected(TRANSFER_ID, AT, REJECTION),
                        TransferSagaStepName.RELEASE,
                        TransferSagaStepOutcome.FAILED));
    }

    @ParameterizedTest
    @MethodSource("kinds")
    void eachKindHasItsStepAndOutcomeAndKeepsItsTransferAndInstant(
            TransferSagaStep step, TransferSagaStepName name, TransferSagaStepOutcome outcome) {
        assertThat(step.getName()).isEqualTo(name);
        assertThat(step.getOutcome()).isEqualTo(outcome);
        assertThat(step.transferId()).isEqualTo(TRANSFER_ID);
        assertThat(step.at()).isEqualTo(AT);
    }

    static Stream<Arguments> missingFields() {
        return Stream.of(
                missing(
                        "Reserve.Reserved without its transfer",
                        () -> new TransferSagaStep.Reserve.Reserved(null, AT),
                        "transferId"),
                missing(
                        "Reserve.Reserved without its instant",
                        () -> new TransferSagaStep.Reserve.Reserved(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Reserve.Rejected without its transfer",
                        () -> new TransferSagaStep.Reserve.Rejected(null, AT, REJECTION),
                        "transferId"),
                missing(
                        "Reserve.Rejected without its instant",
                        () -> new TransferSagaStep.Reserve.Rejected(TRANSFER_ID, null, REJECTION),
                        "at"),
                missing(
                        "Screen.Opened without its transfer",
                        () -> new TransferSagaStep.Screen.Opened(null, AT, DEADLINE),
                        "transferId"),
                missing(
                        "Screen.Opened without its deadline",
                        () -> new TransferSagaStep.Screen.Opened(TRANSFER_ID, AT, null),
                        "deadline"),
                missing(
                        "Screen.Opened without its instant",
                        () -> new TransferSagaStep.Screen.Opened(TRANSFER_ID, null, DEADLINE),
                        "at"),
                missing(
                        "Screen.Cleared without its transfer",
                        () -> new TransferSagaStep.Screen.Cleared(null, AT, SCORE, REASONS),
                        "transferId"),
                missing(
                        "Screen.Cleared without its score",
                        () -> new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, null, REASONS),
                        "score"),
                missing(
                        "Screen.Cleared without its reasons",
                        () -> new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, null),
                        "reasons"),
                missing(
                        "Screen.Cleared without its instant",
                        () -> new TransferSagaStep.Screen.Cleared(TRANSFER_ID, null, SCORE, REASONS),
                        "at"),
                missing(
                        "Screen.FlaggedTooLate without its transfer",
                        () -> new TransferSagaStep.Screen.FlaggedTooLate(null, AT, SCORE, REASONS),
                        "transferId"),
                missing(
                        "Screen.FlaggedTooLate without its score",
                        () -> new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, null, REASONS),
                        "score"),
                missing(
                        "Screen.FlaggedTooLate without its reasons",
                        () -> new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, null),
                        "reasons"),
                missing(
                        "Screen.FlaggedTooLate without its instant",
                        () -> new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, null, SCORE, REASONS),
                        "at"),
                missing(
                        "Confirm.Opened without its transfer",
                        () -> new TransferSagaStep.Confirm.Opened(null, AT, DEADLINE, SCORE, REASONS),
                        "transferId"),
                missing(
                        "Confirm.Opened without its deadline",
                        () -> new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, null, SCORE, REASONS),
                        "deadline"),
                missing(
                        "Confirm.Opened without its score",
                        () -> new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, null, REASONS),
                        "score"),
                missing(
                        "Confirm.Opened without its reasons",
                        () -> new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, null),
                        "reasons"),
                missing(
                        "Confirm.Opened without its instant",
                        () -> new TransferSagaStep.Confirm.Opened(TRANSFER_ID, null, DEADLINE, SCORE, REASONS),
                        "at"),
                missing(
                        "Confirm.Confirmed without its transfer",
                        () -> new TransferSagaStep.Confirm.Confirmed(null, AT),
                        "transferId"),
                missing(
                        "Confirm.Confirmed without its instant",
                        () -> new TransferSagaStep.Confirm.Confirmed(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Post.Posted without its transfer",
                        () -> new TransferSagaStep.Post.Posted(null, AT),
                        "transferId"),
                missing(
                        "Post.Posted without its instant",
                        () -> new TransferSagaStep.Post.Posted(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Post.Rejected without its transfer",
                        () -> new TransferSagaStep.Post.Rejected(null, AT, REJECTION),
                        "transferId"),
                missing(
                        "Post.Rejected without its rejection",
                        () -> new TransferSagaStep.Post.Rejected(TRANSFER_ID, AT, null),
                        "rejection"),
                missing(
                        "Post.Rejected without its instant",
                        () -> new TransferSagaStep.Post.Rejected(TRANSFER_ID, null, REJECTION),
                        "at"),
                missing(
                        "Release.Pending without its transfer",
                        () -> new TransferSagaStep.Release.Pending(null, AT),
                        "transferId"),
                missing(
                        "Release.Pending without its instant",
                        () -> new TransferSagaStep.Release.Pending(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Release.Released without its transfer",
                        () -> new TransferSagaStep.Release.Released(null, AT),
                        "transferId"),
                missing(
                        "Release.Released without its instant",
                        () -> new TransferSagaStep.Release.Released(TRANSFER_ID, null),
                        "at"),
                missing(
                        "Release.Rejected without its transfer",
                        () -> new TransferSagaStep.Release.Rejected(null, AT, REJECTION),
                        "transferId"),
                missing(
                        "Release.Rejected without its rejection",
                        () -> new TransferSagaStep.Release.Rejected(TRANSFER_ID, AT, null),
                        "rejection"),
                missing(
                        "Release.Rejected without its instant",
                        () -> new TransferSagaStep.Release.Rejected(TRANSFER_ID, null, REJECTION),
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
        assertThat(new TransferSagaStep.Reserve.Rejected(TRANSFER_ID, AT, null).rejection())
                .isNull();
    }

    @Test
    void aRejectionMayCarryNoMessage() {
        assertThat(new Rejection("UNAVAILABLE", null).message()).isNull();
    }

    @Test
    void aVerdictKeepsItsReasonsWhenTheListGivenChangesAfterwards() {
        List<String> given = new ArrayList<>(List.of("VELOCITY"));

        TransferSagaStep cleared = new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, given);
        TransferSagaStep flagged = new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, given);
        TransferSagaStep opened = new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, given);
        given.add("NEW_RECIPIENT");

        assertThat(((TransferSagaStep.Screen.Cleared) cleared).reasons()).containsExactly("VELOCITY");
        assertThat(((TransferSagaStep.Screen.FlaggedTooLate) flagged).reasons()).containsExactly("VELOCITY");
        assertThat(((TransferSagaStep.Confirm.Opened) opened).reasons()).containsExactly("VELOCITY");
    }

    @Test
    void aVerdictKeepsAReasonThatIsNull() {
        List<String> given = Arrays.asList("VELOCITY", null);

        assertThat(new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, given).reasons())
                .containsExactly("VELOCITY", null);
        assertThat(new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, AT, SCORE, given).reasons())
                .containsExactly("VELOCITY", null);
        assertThat(new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, given).reasons())
                .containsExactly("VELOCITY", null);
    }

    @Test
    void theConfirmationOpenedOfATransferIsFoundWhateverOtherStepsSurroundIt() {
        TransferSagaStep.Confirm.Opened opened =
                new TransferSagaStep.Confirm.Opened(TRANSFER_ID, AT, DEADLINE, SCORE, REASONS);
        List<TransferSagaStep> steps = List.of(
                new TransferSagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                new TransferSagaStep.Screen.Opened(TRANSFER_ID, AT, Instant.parse("2026-12-01T09:00:00Z")),
                opened,
                new TransferSagaStep.Confirm.Confirmed(TRANSFER_ID, AT),
                new TransferSagaStep.Release.Pending(TRANSFER_ID, AT));

        assertThat(TransferSagaStep.findOpenedConfirmation(steps)).isEqualTo(Optional.of(opened));
    }

    @Test
    void aTransferThatWasNeverAskedToConfirmHasNoConfirmationOpened() {
        List<TransferSagaStep> steps = List.of(
                new TransferSagaStep.Reserve.Reserved(TRANSFER_ID, AT),
                new TransferSagaStep.Screen.Opened(TRANSFER_ID, AT, DEADLINE),
                new TransferSagaStep.Screen.Cleared(TRANSFER_ID, AT, SCORE, REASONS));

        assertThat(TransferSagaStep.findOpenedConfirmation(steps)).isEmpty();
    }
}
