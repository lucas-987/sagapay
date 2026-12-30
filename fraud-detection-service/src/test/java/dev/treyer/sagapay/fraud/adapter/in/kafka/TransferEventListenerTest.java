package dev.treyer.sagapay.fraud.adapter.in.kafka;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransferEventListenerTest {

    private static final UUID EVENT_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");

    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RECIPIENT = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final List<TransferWithReservedFunds> evaluated = new ArrayList<>();
    private final List<String> posted = new ArrayList<>();
    private final TransferEventListener listener = new TransferEventListener(
            evaluated::add, (senderId, recipientId) -> posted.add(senderId + " -> " + recipientId));

    private static TransferEventMessage.Payload data(String eventType) {
        return new TransferEventMessage.Payload(eventType, TRANSFER, SENDER, RECIPIENT, "500.00", "EUR");
    }

    private static TransferEventMessage message(UUID id, TransferEventMessage.Payload data) {
        return new TransferEventMessage(id, data);
    }

    @Test
    void aFundsReservedEventIsEvaluatedWithTheEventIdOfTheEnvelope() {
        listener.onTransferEvent(message(EVENT_ID, data("FundsReserved")));

        assertThat(evaluated)
                .containsExactly(new TransferWithReservedFunds(
                        EVENT_ID, TRANSFER, SENDER, RECIPIENT, Money.newInstance("500.00", "EUR")));
    }

    @ParameterizedTest(name = "{0} is ignored")
    @ValueSource(strings = {"TransferInitiated", "TransferFailed", "TransferBlocked", "SomethingNew"})
    void otherEventTypesAreIgnored(String eventType) {
        listener.onTransferEvent(message(EVENT_ID, data(eventType)));

        assertThat(evaluated).isEmpty();
        assertThat(posted).isEmpty();
    }

    @Test
    void aTransferPostedEventRecordsItsRecipientAndIsNotEvaluated() {
        listener.onTransferEvent(message(EVENT_ID, data("TransferPosted")));

        assertThat(posted).containsExactly(SENDER + " -> " + RECIPIENT);
        assertThat(evaluated).isEmpty();
    }

    @Test
    void aTransferPostedEventWithoutItsRecipientIsRefused() {
        assertThatThrownBy(() -> listener.onTransferEvent(message(
                        EVENT_ID,
                        new TransferEventMessage.Payload("TransferPosted", TRANSFER, SENDER, null, "5.00", "EUR"))))
                .isExactlyInstanceOf(MalformedTransferEventException.class)
                .hasMessage("transfer event has no recipientId");

        assertThat(posted).isEmpty();
    }

    static Stream<Arguments> malformedReservations() {
        return Stream.of(
                malformed("no data", EVENT_ID, null, "transfer event has no data"),
                malformed("no event type", EVENT_ID, data(null), "transfer event has no eventType"),
                malformed("no id", null, data("FundsReserved"), "transfer event has no id"),
                malformed(
                        "no transferId",
                        EVENT_ID,
                        new TransferEventMessage.Payload("FundsReserved", null, SENDER, RECIPIENT, "5.00", "EUR"),
                        "transfer event has no transferId"),
                malformed(
                        "no senderId",
                        EVENT_ID,
                        new TransferEventMessage.Payload("FundsReserved", TRANSFER, null, RECIPIENT, "5.00", "EUR"),
                        "transfer event has no senderId"),
                malformed(
                        "no recipientId",
                        EVENT_ID,
                        new TransferEventMessage.Payload("FundsReserved", TRANSFER, SENDER, null, "5.00", "EUR"),
                        "transfer event has no recipientId"),
                malformed(
                        "no amount",
                        EVENT_ID,
                        new TransferEventMessage.Payload("FundsReserved", TRANSFER, SENDER, RECIPIENT, null, "EUR"),
                        "transfer event has no amount"),
                malformed(
                        "no currency",
                        EVENT_ID,
                        new TransferEventMessage.Payload("FundsReserved", TRANSFER, SENDER, RECIPIENT, "5.00", null),
                        "transfer event has no currency"),
                malformed(
                        "an unknown currency",
                        EVENT_ID,
                        new TransferEventMessage.Payload("FundsReserved", TRANSFER, SENDER, RECIPIENT, "5.00", "ZZZ"),
                        "transfer event has an invalid amount or currency"),
                malformed(
                        "an amount finer than four decimals",
                        EVENT_ID,
                        new TransferEventMessage.Payload(
                                "FundsReserved", TRANSFER, SENDER, RECIPIENT, "5.00001", "EUR"),
                        "transfer event has an invalid amount or currency"),
                invalidAmount("FundsReserved", "1e3"),
                invalidAmount("FundsReserved", "+5"),
                invalidAmount("FundsReserved", "-5"),
                invalidAmount("FundsReserved", "80.001"),
                invalidAmount("TransferPosted", "1e3"),
                invalidAmount("TransferInitiated", "1e3"));
    }

    private static Arguments invalidAmount(String eventType, String amount) {
        return malformed(
                "a " + eventType + " amount of " + amount,
                EVENT_ID,
                new TransferEventMessage.Payload(eventType, TRANSFER, SENDER, RECIPIENT, amount, "EUR"),
                "transfer event has an invalid amount or currency");
    }

    private static Arguments malformed(
            String name, UUID id, TransferEventMessage.Payload data, String expectedMessage) {
        return Arguments.of(name, message(id, data), expectedMessage);
    }

    @ParameterizedTest(name = "an event with {0} is refused")
    @MethodSource("malformedReservations")
    void aMalformedEventIsRefusedWithoutAnyEffect(String name, TransferEventMessage message, String expectedMessage) {
        assertThatThrownBy(() -> listener.onTransferEvent(message))
                .isExactlyInstanceOf(MalformedTransferEventException.class)
                .hasMessage(expectedMessage);

        assertThat(evaluated).isEmpty();
        assertThat(posted).isEmpty();
    }
}
