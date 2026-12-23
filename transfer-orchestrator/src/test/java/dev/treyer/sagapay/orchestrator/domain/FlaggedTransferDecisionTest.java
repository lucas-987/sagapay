package dev.treyer.sagapay.orchestrator.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlaggedTransferDecisionTest {

    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final Instant VERDICT_AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Duration WINDOW = Duration.ofSeconds(120);
    private static final Duration MARGIN = Duration.ofSeconds(5);
    private static final BigDecimal SCORE = new BigDecimal("0.9000");
    private static final List<String> REASONS = List.of("NEW_RECIPIENT", "VELOCITY");
    private static final ScreeningResult FLAGGED =
            new ScreeningResult(UUID.randomUUID(), TRANSFER_ID, ScreeningDecision.FLAGGED, SCORE, REASONS);

    private static FlaggedTransferDecision awaitConfirmation(Instant verdictAt, Instant deadline, boolean shortened) {
        return new FlaggedTransferDecision.AwaitConfirmation(
                new TransferSagaStep.Confirm.Opened(TRANSFER_ID, verdictAt, deadline, SCORE, REASONS), shortened);
    }

    private static FlaggedTransferDecision failAtOnce(Instant verdictAt) {
        return new FlaggedTransferDecision.FailAtOnce(
                new TransferSagaStep.Screen.FlaggedTooLate(TRANSFER_ID, verdictAt, SCORE, REASONS));
    }

    private static FlaggedTransferDecision decide(Instant verdictAt, Instant reservationExpiresAt) {
        return decide(verdictAt, reservationExpiresAt, WINDOW, MARGIN);
    }

    static Stream<Arguments> reservations() {
        Instant windowEnd = VERDICT_AT.plusSeconds(120);
        Instant nanosVerdict = Instant.parse("2026-12-01T10:00:00.123456789Z");
        return Stream.of(
                Arguments.argumentSet(
                        "the window ends well before the limit",
                        VERDICT_AT,
                        VERDICT_AT.plusSeconds(600),
                        awaitConfirmation(VERDICT_AT, windowEnd, false)),
                Arguments.argumentSet(
                        "the window ends one millisecond before the limit",
                        VERDICT_AT,
                        VERDICT_AT.plusMillis(125_001),
                        awaitConfirmation(VERDICT_AT, windowEnd, false)),
                Arguments.argumentSet(
                        "the window ends exactly at the limit",
                        VERDICT_AT,
                        VERDICT_AT.plusSeconds(125),
                        awaitConfirmation(VERDICT_AT, windowEnd, false)),
                Arguments.argumentSet(
                        "the window would end one millisecond after the limit",
                        VERDICT_AT,
                        VERDICT_AT.plusMillis(124_999),
                        awaitConfirmation(VERDICT_AT, VERDICT_AT.plusMillis(119_999), true)),
                Arguments.argumentSet(
                        "the window would end long after the limit",
                        VERDICT_AT,
                        VERDICT_AT.plusSeconds(60),
                        awaitConfirmation(VERDICT_AT, VERDICT_AT.plusSeconds(55), true)),
                Arguments.argumentSet(
                        "the limit is one millisecond after the verdict",
                        VERDICT_AT,
                        VERDICT_AT.plusMillis(5_001),
                        awaitConfirmation(VERDICT_AT, VERDICT_AT.plusMillis(1), true)),
                Arguments.argumentSet(
                        "the limit is exactly the verdict time",
                        VERDICT_AT,
                        VERDICT_AT.plusSeconds(5),
                        failAtOnce(VERDICT_AT)),
                Arguments.argumentSet(
                        "the limit is one millisecond before the verdict",
                        VERDICT_AT,
                        VERDICT_AT.plusMillis(4_999),
                        failAtOnce(VERDICT_AT)),
                Arguments.argumentSet(
                        "the reservation expires before the margin",
                        VERDICT_AT,
                        VERDICT_AT.plusSeconds(3),
                        failAtOnce(VERDICT_AT)),
                Arguments.argumentSet(
                        "the reservation has already expired",
                        VERDICT_AT,
                        VERDICT_AT.minusSeconds(1),
                        failAtOnce(VERDICT_AT)),
                Arguments.argumentSet(
                        "the window end is kept to the microsecond",
                        nanosVerdict,
                        nanosVerdict.plusSeconds(600),
                        awaitConfirmation(nanosVerdict, Instant.parse("2026-12-01T10:02:00.123456Z"), false)),
                Arguments.argumentSet(
                        "the limit is kept to the microsecond",
                        nanosVerdict,
                        Instant.parse("2026-12-01T10:00:20.987654321Z"),
                        awaitConfirmation(nanosVerdict, Instant.parse("2026-12-01T10:00:15.987654Z"), true)),
                Arguments.argumentSet(
                        "a limit that the microsecond cut brings back to the verdict is too late",
                        nanosVerdict,
                        Instant.parse("2026-12-01T10:00:05.123456999Z"),
                        failAtOnce(nanosVerdict)));
    }

    @ParameterizedTest
    @MethodSource("reservations")
    void aFlaggedTransferIsBlockedUntilTheCappedDeadlineOrFailsAtOnce(
            Instant verdictAt, Instant reservationExpiresAt, FlaggedTransferDecision expected) {
        assertThat(decide(verdictAt, reservationExpiresAt)).isEqualTo(expected);
    }

    private static FlaggedTransferDecision decide(
            Instant verdictAt, Instant expiresAt, Duration window, Duration margin) {
        return FlaggedTransferDecision.fromScreeningResult(FLAGGED, verdictAt, expiresAt, window, margin);
    }

    @Test
    void theBlockedStepHoldsACopyOfTheReasonsOfTheFraudResult() {
        List<String> reasons = new ArrayList<>(REASONS);
        ScreeningResult result =
                new ScreeningResult(UUID.randomUUID(), TRANSFER_ID, ScreeningDecision.FLAGGED, SCORE, reasons);

        FlaggedTransferDecision blocked = FlaggedTransferDecision.fromScreeningResult(
                result, VERDICT_AT, VERDICT_AT.plusSeconds(600), WINDOW, MARGIN);
        reasons.add("CHANGED AFTERWARDS");

        assertThat(blocked).isEqualTo(awaitConfirmation(VERDICT_AT, VERDICT_AT.plusSeconds(120), false));
    }

    @Test
    void theFailedStepHoldsACopyOfTheReasonsOfTheFraudResult() {
        List<String> reasons = new ArrayList<>(REASONS);
        ScreeningResult result =
                new ScreeningResult(UUID.randomUUID(), TRANSFER_ID, ScreeningDecision.FLAGGED, SCORE, reasons);

        FlaggedTransferDecision failed = FlaggedTransferDecision.fromScreeningResult(
                result, VERDICT_AT, VERDICT_AT.plusSeconds(1), WINDOW, MARGIN);
        reasons.add("CHANGED AFTERWARDS");

        assertThat(failed).isEqualTo(failAtOnce(VERDICT_AT));
    }

    @Test
    void aWindowOfZeroLeavesNoTimeToConfirm() {
        assertThat(decide(VERDICT_AT, VERDICT_AT.plusSeconds(600), Duration.ZERO, MARGIN))
                .isEqualTo(failAtOnce(VERDICT_AT));
    }

    @Test
    void aNegativeWindowLeavesNoTimeToConfirm() {
        assertThat(decide(VERDICT_AT, VERDICT_AT.plusSeconds(600), Duration.ofSeconds(-1), MARGIN))
                .isEqualTo(failAtOnce(VERDICT_AT));
    }

    @Test
    void aMarginOfZeroLetsTheDeadlineReachTheReservationExpiry() {
        assertThat(decide(VERDICT_AT, VERDICT_AT.plusSeconds(60), WINDOW, Duration.ZERO))
                .isEqualTo(awaitConfirmation(VERDICT_AT, VERDICT_AT.plusSeconds(60), true));
    }

    @Test
    void aNegativeMarginPushesTheLimitPastTheReservationExpiry() {
        assertThat(decide(VERDICT_AT, VERDICT_AT.plusSeconds(60), WINDOW, Duration.ofSeconds(-5)))
                .isEqualTo(awaitConfirmation(VERDICT_AT, VERDICT_AT.plusSeconds(65), true));
    }

    @ParameterizedTest
    @MethodSource("missingArguments")
    void aMissingArgumentIsRefusedWithItsName(
            ScreeningResult result,
            Instant verdictAt,
            Instant expiresAt,
            Duration window,
            Duration margin,
            String name) {
        assertThatThrownBy(
                        () -> FlaggedTransferDecision.fromScreeningResult(result, verdictAt, expiresAt, window, margin))
                .isInstanceOf(NullPointerException.class)
                .hasMessage(name);
    }

    static Stream<Arguments> missingArguments() {
        Instant expires = VERDICT_AT.plusSeconds(600);
        return Stream.of(
                Arguments.argumentSet("result", null, VERDICT_AT, expires, WINDOW, MARGIN, "result"),
                Arguments.argumentSet("verdictAt", FLAGGED, null, expires, WINDOW, MARGIN, "verdictAt"),
                Arguments.argumentSet(
                        "reservationExpiresAt", FLAGGED, VERDICT_AT, null, WINDOW, MARGIN, "reservationExpiresAt"),
                Arguments.argumentSet("window", FLAGGED, VERDICT_AT, expires, null, MARGIN, "window"),
                Arguments.argumentSet("margin", FLAGGED, VERDICT_AT, expires, WINDOW, null, "margin"));
    }
}
