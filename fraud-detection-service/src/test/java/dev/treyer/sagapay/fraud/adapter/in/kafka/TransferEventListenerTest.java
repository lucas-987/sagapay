package dev.treyer.sagapay.fraud.adapter.in.kafka;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.SchemaRegistryUnavailableException;
import dev.treyer.sagapay.common.event.UnreadableEventException;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TransferEventListenerTest {

    private static final UUID EVENT_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");

    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RECIPIENT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final byte[] VALUE = {0, 0, 0, 0, 1};

    private final AvroEventDecoder decoder = mock(AvroEventDecoder.class);
    private final List<TransferWithReservedFunds> evaluated = new ArrayList<>();
    private final List<String> posted = new ArrayList<>();
    private final TransferEventListener listener = new TransferEventListener(
            decoder, evaluated::add, (senderId, recipientId) -> posted.add(senderId + " -> " + recipientId));

    private static FundsReserved reserved(String amount, String currency) {
        return new FundsReserved(TRANSFER, SENDER, RECIPIENT, amount, currency);
    }

    private static TransferPosted transferPosted(String amount) {
        return new TransferPosted(TRANSFER, SENDER, RECIPIENT, amount, "EUR");
    }

    /** A record under the headers the listener reads; a null argument leaves its header out. */
    private static ConsumerRecord<String, byte[]> record(String id, String type, byte[] value) {
        ConsumerRecord<String, byte[]> record =
                new ConsumerRecord<>("payments.transfers", 0, 0L, SENDER.toString(), value);
        if (id != null) {
            record.headers().add("ce_id", id.getBytes(StandardCharsets.UTF_8));
        }
        if (type != null) {
            record.headers().add("ce_type", type.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    private void deliver(String type, SpecificRecord event) {
        when(decoder.decode(VALUE)).thenReturn(event);
        listener.onTransferEvent(record(EVENT_ID.toString(), type, VALUE));
    }

    @Test
    void aFundsReservedEventIsEvaluatedWithTheEventIdOfItsHeader() {
        deliver("FundsReserved.v1", reserved("500.00", "EUR"));

        assertThat(evaluated)
                .containsExactly(new TransferWithReservedFunds(
                        EVENT_ID, TRANSFER, SENDER, RECIPIENT, Money.newInstance("500.00", "EUR")));
    }

    @Test
    void aTransferPostedEventRecordsItsRecipientAndIsNotEvaluated() {
        deliver("TransferPosted.v1", transferPosted("500.00"));

        assertThat(posted).containsExactly(SENDER + " -> " + RECIPIENT);
        assertThat(evaluated).isEmpty();
    }

    @ParameterizedTest(name = "{0} is ignored")
    @ValueSource(
            strings = {
                "TransferInitiated.v1",
                "TransferFailed.v1",
                "TransferBlocked.v1",
                "SomethingNew.v1",
                "FundsReserved.v2",
                "TransferPosted"
            })
    void otherEventTypesAreAcknowledgedWithoutBeingDecoded(String type) {
        listener.onTransferEvent(record(EVENT_ID.toString(), type, VALUE));

        assertThat(evaluated).isEmpty();
        assertThat(posted).isEmpty();
        verifyNoInteractions(decoder);
    }

    static Stream<Arguments> unusableRecords() {
        String id = EVENT_ID.toString();
        return Stream.of(
                Arguments.argumentSet("no value", record(id, "FundsReserved.v1", null), "transfer event has no value"),
                Arguments.argumentSet(
                        "no type header", record(id, null, VALUE), "transfer event has no ce_type header"),
                Arguments.argumentSet(
                        "no id header", record(null, "FundsReserved.v1", VALUE), "transfer event has no ce_id header"),
                Arguments.argumentSet(
                        "an id that is not a uuid",
                        record("abc", "FundsReserved.v1", VALUE),
                        "transfer event has an invalid id"));
    }

    @ParameterizedTest
    @MethodSource("unusableRecords")
    void aRecordThatLacksWhatTheListenerReadsIsRefused(ConsumerRecord<String, byte[]> record, String message) {
        assertThatThrownBy(() -> listener.onTransferEvent(record))
                .isExactlyInstanceOf(MalformedTransferEventException.class)
                .hasMessage(message);

        assertThat(evaluated).isEmpty();
        assertThat(posted).isEmpty();
    }

    static Stream<Arguments> unusableEvents() {
        String invalid = "transfer event has an invalid amount or currency";
        return Stream.of(
                Arguments.argumentSet("an unknown currency", "FundsReserved.v1", reserved("5.00", "ZZZ"), invalid),
                Arguments.argumentSet(
                        "an amount finer than four decimals", "FundsReserved.v1", reserved("5.00001", "EUR"), invalid),
                Arguments.argumentSet("an exponent", "FundsReserved.v1", reserved("1e3", "EUR"), invalid),
                Arguments.argumentSet("a plus sign", "FundsReserved.v1", reserved("+5", "EUR"), invalid),
                Arguments.argumentSet("a negative amount", "FundsReserved.v1", reserved("-5", "EUR"), invalid),
                Arguments.argumentSet(
                        "an amount finer than its currency", "FundsReserved.v1", reserved("80.001", "EUR"), invalid),
                Arguments.argumentSet(
                        "a posted transfer with an exponent", "TransferPosted.v1", transferPosted("1e3"), invalid),
                Arguments.argumentSet(
                        "an event its type does not name",
                        "TransferPosted.v1",
                        reserved("5.00", "EUR"),
                        "transfer event does not hold the event its type names"));
    }

    @ParameterizedTest
    @MethodSource("unusableEvents")
    void anEventTheListenerCannotUseIsRefusedWithoutAnyEffect(String type, SpecificRecord event, String message) {
        assertThatThrownBy(() -> deliver(type, event))
                .isExactlyInstanceOf(MalformedTransferEventException.class)
                .hasMessage(message);

        assertThat(evaluated).isEmpty();
        assertThat(posted).isEmpty();
    }

    @Test
    void anUnreadableValueIsRefused() {
        UnreadableEventException cause = new UnreadableEventException("bytes are left after the record");
        when(decoder.decode(VALUE)).thenThrow(cause);

        assertThatThrownBy(() -> listener.onTransferEvent(record(EVENT_ID.toString(), "FundsReserved.v1", VALUE)))
                .isExactlyInstanceOf(MalformedTransferEventException.class)
                .hasMessage("transfer event is not readable")
                .hasCause(cause);
    }

    @Test
    void aRegistryOutageIsNotAMalformedEvent() {
        SchemaRegistryUnavailableException outage = new SchemaRegistryUnavailableException("down", null);
        when(decoder.decode(VALUE)).thenThrow(outage);

        assertThatThrownBy(() -> listener.onTransferEvent(record(EVENT_ID.toString(), "FundsReserved.v1", VALUE)))
                .isSameAs(outage);
    }
}
