package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.SchemaRegistryUnavailableException;
import dev.treyer.sagapay.common.event.UnreadableEventException;
import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FraudResultListenerTest {

    private static final UUID EVENT_ID = UUID.fromString("6f0c5b8e-5d0e-4a39-9a1e-3f1d2b7c9a10");
    private static final UUID TRANSFER_ID = UUID.fromString("0b7f2a4c-1c53-4a3b-8c55-6a5a1d9f7e21");
    private static final Instant DECIDED_AT = Instant.parse("2026-11-01T10:00:00Z");
    private static final byte[] VALUE = {0, 0, 0, 0, 7, 42};

    private final List<ScreeningResult> applied = new ArrayList<>();
    private final AvroEventDecoder decoder = mock(AvroEventDecoder.class);
    private final FraudResultListener listener = new FraudResultListener(applied::add, decoder);

    private static TransferCleared cleared(double score, List<ScreeningRule> reasons) {
        return new TransferCleared(TRANSFER_ID, UUID.randomUUID(), score, reasons, "v1", DECIDED_AT);
    }

    private static TransferFlagged flagged(double score) {
        return new TransferFlagged(
                TRANSFER_ID, UUID.randomUUID(), score, List.of(ScreeningRule.VELOCITY), "v1", DECIDED_AT);
    }

    /** A null argument leaves its header or the value out. */
    private static ConsumerRecord<String, byte[]> record(String id, String type, byte[] value) {
        ConsumerRecord<String, byte[]> record =
                new ConsumerRecord<>("payments.fraud.results", 0, 0, TRANSFER_ID.toString(), value);
        if (id != null) {
            record.headers().add("ce_id", id.getBytes(StandardCharsets.UTF_8));
        }
        if (type != null) {
            record.headers().add("ce_type", type.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Test
    void aClearedResultIsHandedToTheUseCaseWithItsEventId() {
        when(decoder.decode(VALUE))
                .thenReturn(cleared(0.15, List.of(ScreeningRule.AMOUNT_ROUND, ScreeningRule.NEW_RECIPIENT)));

        listener.onFraudResult(record(EVENT_ID.toString(), "TransferCleared.v1", VALUE));

        assertThat(applied)
                .containsExactly(new ScreeningResult(
                        EVENT_ID,
                        TRANSFER_ID,
                        ScreeningDecision.CLEARED,
                        new BigDecimal("0.15"),
                        List.of("AMOUNT_ROUND", "NEW_RECIPIENT")));
    }

    @Test
    void aFlaggedResultIsHandedToTheUseCaseAsFlagged() {
        when(decoder.decode(VALUE)).thenReturn(flagged(0.9));

        listener.onFraudResult(record(EVENT_ID.toString(), "TransferFlagged.v1", VALUE));

        assertThat(applied)
                .containsExactly(new ScreeningResult(
                        EVENT_ID, TRANSFER_ID, ScreeningDecision.FLAGGED, new BigDecimal("0.9"), List.of("VELOCITY")));
    }

    @ParameterizedTest(name = "a score of {0} is accepted")
    @ValueSource(doubles = {0.0, 1.0})
    void theScoreBoundsAreAccepted(double score) {
        when(decoder.decode(VALUE)).thenReturn(cleared(score, List.of()));

        listener.onFraudResult(record(EVENT_ID.toString(), "TransferCleared.v1", VALUE));

        assertThat(applied)
                .containsExactly(new ScreeningResult(
                        EVENT_ID, TRANSFER_ID, ScreeningDecision.CLEARED, BigDecimal.valueOf(score), List.of()));
    }

    static Stream<Arguments> recordsRefusedBeforeDecoding() {
        String id = EVENT_ID.toString();
        return Stream.of(
                Arguments.of("no value", record(id, "TransferCleared.v1", null), "fraud result has no value"),
                Arguments.of("no type", record(id, null, VALUE), "fraud result has no ce_type header"),
                Arguments.of(
                        "unknown type",
                        record(id, "TransferHeld.v1", VALUE),
                        "fraud result has an unknown type or version"),
                Arguments.of(
                        "unknown version",
                        record(id, "TransferCleared.v2", VALUE),
                        "fraud result has an unknown type or version"),
                Arguments.of("no id", record(null, "TransferCleared.v1", VALUE), "fraud result has no ce_id header"),
                Arguments.of(
                        "invalid id", record("abc", "TransferCleared.v1", VALUE), "fraud result has an invalid id"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("recordsRefusedBeforeDecoding")
    void aRecordWithUnusableHeadersIsRefusedWithoutDecoding(
            String name, ConsumerRecord<String, byte[]> record, String message) {
        assertThatThrownBy(() -> listener.onFraudResult(record))
                .isExactlyInstanceOf(MalformedFraudResultException.class)
                .hasMessage(message);
        assertThat(applied).isEmpty();
        verifyNoInteractions(decoder);
    }

    @Test
    void anUnreadableValueIsRefused() {
        when(decoder.decode(VALUE)).thenThrow(new UnreadableEventException("no"));

        assertThatThrownBy(() -> listener.onFraudResult(record(EVENT_ID.toString(), "TransferCleared.v1", VALUE)))
                .isExactlyInstanceOf(MalformedFraudResultException.class)
                .hasMessage("fraud result is not readable")
                .hasCauseExactlyInstanceOf(UnreadableEventException.class);
        assertThat(applied).isEmpty();
    }

    // Worth retrying, unlike a record no reader can use.
    @Test
    void anUnavailableRegistryIsNotTakenForAMalformedRecord() {
        SchemaRegistryUnavailableException failure =
                new SchemaRegistryUnavailableException("down", new IOException("connection refused"));
        when(decoder.decode(VALUE)).thenThrow(failure);

        assertThatThrownBy(() -> listener.onFraudResult(record(EVENT_ID.toString(), "TransferCleared.v1", VALUE)))
                .isSameAs(failure);
    }

    @Test
    void aValueThatIsNotTheEventItsTypeNamesIsRefused() {
        when(decoder.decode(VALUE)).thenReturn(cleared(0.1, List.of()));

        assertThatThrownBy(() -> listener.onFraudResult(record(EVENT_ID.toString(), "TransferFlagged.v1", VALUE)))
                .isExactlyInstanceOf(MalformedFraudResultException.class)
                .hasMessage("fraud result does not hold the event its type names");
        assertThat(applied).isEmpty();
    }

    @ParameterizedTest(name = "a score of {0} is refused")
    @ValueSource(doubles = {-0.01, 1.01, Double.NaN, Double.POSITIVE_INFINITY})
    void aScoreOutsideZeroToOneIsRefused(double score) {
        when(decoder.decode(VALUE)).thenReturn(cleared(score, List.of()));

        assertThatThrownBy(() -> listener.onFraudResult(record(EVENT_ID.toString(), "TransferCleared.v1", VALUE)))
                .isExactlyInstanceOf(MalformedFraudResultException.class)
                .hasMessage("fraud result has an invalid score");
        assertThat(applied).isEmpty();
    }
}
