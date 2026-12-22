package dev.treyer.sagapay.fraud.application.port.out;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferCleared;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferFlagged;
import dev.treyer.sagapay.fraud.domain.FraudAssessment;
import dev.treyer.sagapay.fraud.domain.FraudDecision;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutgoingFraudResultEventTest {

    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final BigDecimal SCORE = new BigDecimal("0.70");
    private static final List<FraudRule> REASONS = List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND);
    private static final String MODEL = "rules-v1";
    private static final Instant AT = Instant.parse("2026-03-01T10:15:30Z");

    static Stream<Arguments> missingFields() {
        return Stream.of(
                Arguments.argumentSet(
                        "TransferCleared without its transfer",
                        (ThrowingCallable) () -> new TransferCleared(null, SENDER, SCORE, REASONS, MODEL, AT),
                        "transferId"),
                Arguments.argumentSet(
                        "TransferCleared without its sender",
                        (ThrowingCallable) () -> new TransferCleared(TRANSFER, null, SCORE, REASONS, MODEL, AT),
                        "senderId"),
                Arguments.argumentSet(
                        "TransferCleared without its score",
                        (ThrowingCallable) () -> new TransferCleared(TRANSFER, SENDER, null, REASONS, MODEL, AT),
                        "score"),
                Arguments.argumentSet(
                        "TransferCleared without its reasons",
                        (ThrowingCallable) () -> new TransferCleared(TRANSFER, SENDER, SCORE, null, MODEL, AT),
                        "reasons"),
                Arguments.argumentSet(
                        "TransferCleared without its model version",
                        (ThrowingCallable) () -> new TransferCleared(TRANSFER, SENDER, SCORE, REASONS, null, AT),
                        "modelVersion"),
                Arguments.argumentSet(
                        "TransferCleared without its instant",
                        (ThrowingCallable) () -> new TransferCleared(TRANSFER, SENDER, SCORE, REASONS, MODEL, null),
                        "occurredAt"),
                Arguments.argumentSet(
                        "TransferFlagged without its transfer",
                        (ThrowingCallable) () -> new TransferFlagged(null, SENDER, SCORE, REASONS, MODEL, AT),
                        "transferId"),
                Arguments.argumentSet(
                        "TransferFlagged without its sender",
                        (ThrowingCallable) () -> new TransferFlagged(TRANSFER, null, SCORE, REASONS, MODEL, AT),
                        "senderId"),
                Arguments.argumentSet(
                        "TransferFlagged without its score",
                        (ThrowingCallable) () -> new TransferFlagged(TRANSFER, SENDER, null, REASONS, MODEL, AT),
                        "score"),
                Arguments.argumentSet(
                        "TransferFlagged without its reasons",
                        (ThrowingCallable) () -> new TransferFlagged(TRANSFER, SENDER, SCORE, null, MODEL, AT),
                        "reasons"),
                Arguments.argumentSet(
                        "TransferFlagged without its model version",
                        (ThrowingCallable) () -> new TransferFlagged(TRANSFER, SENDER, SCORE, REASONS, null, AT),
                        "modelVersion"),
                Arguments.argumentSet(
                        "TransferFlagged without its instant",
                        (ThrowingCallable) () -> new TransferFlagged(TRANSFER, SENDER, SCORE, REASONS, MODEL, null),
                        "occurredAt"));
    }

    @ParameterizedTest
    @MethodSource("missingFields")
    @DisplayName("A fraud result cannot be built without a field its contract requires")
    void aFraudResultRefusesAMissingField(ThrowingCallable build, String field) {
        assertThatThrownBy(build)
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage(field);
    }

    static Stream<Arguments> resultsBuiltFrom() {
        return Stream.of(
                Arguments.argumentSet("TransferCleared", (Function<List<FraudRule>, OutgoingFraudResultEvent>)
                        reasons -> new TransferCleared(TRANSFER, SENDER, SCORE, reasons, MODEL, AT)),
                Arguments.argumentSet("TransferFlagged", (Function<List<FraudRule>, OutgoingFraudResultEvent>)
                        reasons -> new TransferFlagged(TRANSFER, SENDER, SCORE, reasons, MODEL, AT)));
    }

    @ParameterizedTest
    @MethodSource("resultsBuiltFrom")
    @DisplayName("A fraud result keeps the reasons it was built with, whatever happens to the list given")
    void aFraudResultKeepsItsReasons(Function<List<FraudRule>, OutgoingFraudResultEvent> build) {
        List<FraudRule> reasons = new ArrayList<>(List.of(FraudRule.VELOCITY));
        OutgoingFraudResultEvent result = build.apply(reasons);

        reasons.add(FraudRule.AMOUNT_ROUND);

        assertThat(result.reasons()).containsExactly(FraudRule.VELOCITY);
        assertThatThrownBy(() -> result.reasons().add(FraudRule.AMOUNT_ROUND))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("A cleared assessment is reported as a cleared transfer, with the instant of the decision")
    void aClearedAssessmentGivesATransferCleared() {
        TransferWithReservedFunds transfer = new TransferWithReservedFunds(
                UUID.randomUUID(), TRANSFER, SENDER, UUID.randomUUID(), Money.newInstance("25.00", "EUR"));

        assertThat(OutgoingFraudResultEvent.fromFraudAssessment(
                        transfer, new FraudAssessment(SCORE, FraudDecision.CLEARED, REASONS, MODEL), AT))
                .isEqualTo(new TransferCleared(TRANSFER, SENDER, SCORE, REASONS, MODEL, AT));
    }

    @Test
    @DisplayName("A flagged assessment is reported as a flagged transfer, with the instant of the decision")
    void aFlaggedAssessmentGivesATransferFlagged() {
        TransferWithReservedFunds transfer = new TransferWithReservedFunds(
                UUID.randomUUID(), TRANSFER, SENDER, UUID.randomUUID(), Money.newInstance("25.00", "EUR"));

        assertThat(OutgoingFraudResultEvent.fromFraudAssessment(
                        transfer, new FraudAssessment(SCORE, FraudDecision.FLAGGED, REASONS, MODEL), AT))
                .isEqualTo(new TransferFlagged(TRANSFER, SENDER, SCORE, REASONS, MODEL, AT));
    }
}
