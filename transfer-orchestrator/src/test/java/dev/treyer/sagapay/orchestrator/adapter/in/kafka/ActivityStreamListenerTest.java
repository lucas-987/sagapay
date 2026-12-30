package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.SchemaRegistryUnavailableException;
import dev.treyer.sagapay.orchestrator.EventPayloads;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ActivityStreamListenerTest {

    private static final UUID EVENT_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID TRANSFER_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID SENDER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID RECIPIENT = UUID.fromString("44444444-4444-4444-8444-444444444444");

    private final List<TransferEvent> relayed = new ArrayList<>();
    private final ActivityStreamListener listener = new ActivityStreamListener(relayed::add, EventPayloads.decoder());
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger listenerLogger = (Logger) LoggerFactory.getLogger(ActivityStreamListener.class);

    @BeforeEach
    void captureLogs() {
        logs.start();
        listenerLogger.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        listenerLogger.detachAppender(logs);
    }

    /** A record under the headers the listener reads; a null argument leaves its header out. */
    private static ConsumerRecord<String, byte[]> record(String id, String type, byte[] value) {
        ConsumerRecord<String, byte[]> record =
                new ConsumerRecord<>("payments.transfers", 0, 7L, SENDER.toString(), value);
        if (id != null) {
            record.headers().add("ce_id", id.getBytes(StandardCharsets.UTF_8));
        }
        if (type != null) {
            record.headers().add("ce_type", type.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    private static byte[] posted(String amount, String currency) {
        return EventPayloads.encode(new TransferPosted(TRANSFER_ID, SENDER, RECIPIENT, amount, currency));
    }

    private static byte[] blocked(Instant deadline) {
        return EventPayloads.encode(new TransferBlocked(TRANSFER_ID, SENDER, RECIPIENT, "80.0000", "EUR", deadline));
    }

    private static byte[] failed(FailureReason reason) {
        return EventPayloads.encode(new TransferFailed(TRANSFER_ID, SENDER, RECIPIENT, "80.0000", "EUR", reason));
    }

    static Stream<Arguments> unusableRecords() {
        String id = EVENT_ID.toString();
        String type = "TransferPosted.v1";
        byte[] ok = posted("80.0000", "EUR");
        String lacking = "record lacks a field the stream needs";
        String unreadable = "record is not readable";
        String unusable = "record has a value the stream cannot read";
        byte[] unknownSchema = ok.clone();
        unknownSchema[1] = 0x7f;
        return Stream.of(
                Arguments.argumentSet("no value", id, type, null, "record has no value"),
                Arguments.argumentSet(
                        "bytes that are not Avro", id, type, "not avro {".getBytes(StandardCharsets.UTF_8), unreadable),
                Arguments.argumentSet("an unknown schema identifier", id, type, unknownSchema, unreadable),
                Arguments.argumentSet("a truncated record", id, type, Arrays.copyOf(ok, ok.length - 3), unreadable),
                Arguments.argumentSet("no event id", null, type, ok, lacking),
                Arguments.argumentSet("no type", id, null, ok, lacking),
                Arguments.argumentSet(
                        "a type that names another event",
                        id,
                        "TransferFailed.v1",
                        ok,
                        "record does not hold the event its type names"),
                Arguments.argumentSet(
                        "no confirmation deadline on a blocked event",
                        id,
                        "TransferBlocked.v1",
                        blocked((Instant) null),
                        lacking),
                Arguments.argumentSet("no reason on a failed event", id, "TransferFailed.v1", failed(null), lacking),
                Arguments.argumentSet("an event id that is not a uuid", "abc", type, ok, unusable),
                Arguments.argumentSet("an amount that is not a number", id, type, posted("eighty", "EUR"), unusable),
                Arguments.argumentSet("an amount with an exponent", id, type, posted("1e3", "EUR"), unusable),
                Arguments.argumentSet("a negative amount", id, type, posted("-5", "EUR"), unusable),
                Arguments.argumentSet("an amount finer than its currency", id, type, posted("80.001", "EUR"), unusable),
                Arguments.argumentSet("an unknown currency", id, type, posted("80", "ZZZ"), unusable));
    }

    private static TransferEvent transferEvent(
            TransferEvent.Outcome outcome, TransferFailureReason reason, Instant deadline) {
        return new TransferEvent(
                EVENT_ID, outcome, TRANSFER_ID, SENDER, RECIPIENT, new BigDecimal("80.0000"), "EUR", reason, deadline);
    }

    static Stream<Arguments> streamedEvents() {
        Instant deadline = Instant.parse("2026-11-01T10:02:00.123456Z");
        return Stream.of(
                Arguments.of(
                        "TransferPosted.v1",
                        posted("80.0000", "EUR"),
                        transferEvent(TransferEvent.Outcome.POSTED, null, null)),
                Arguments.of(
                        "TransferBlocked.v1",
                        blocked(deadline),
                        transferEvent(TransferEvent.Outcome.BLOCKED, null, deadline)),
                Arguments.of(
                        "TransferFailed.v1",
                        failed(FailureReason.INSUFFICIENT_FUNDS),
                        transferEvent(TransferEvent.Outcome.FAILED, TransferFailureReason.INSUFFICIENT_FUNDS, null)),
                // What a reason added after the schema of this service is read as.
                Arguments.of(
                        "TransferFailed.v1",
                        failed(FailureReason.UNKNOWN),
                        transferEvent(TransferEvent.Outcome.FAILED, null, null)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamedEvents")
    @DisplayName("Each type the stream reads is handed on with the id of its header and the fields of its record")
    void eachStreamedTypeIsHandedOn(String type, byte[] value, TransferEvent expected) {
        listener.onTransferEvent(record(EVENT_ID.toString(), type, value));

        assertThat(relayed).containsExactly(expected);
        assertThat(logs.list).isEmpty();
    }

    @ParameterizedTest(name = "{0} is ignored")
    @ValueSource(
            strings = {
                "TransferInitiated.v1",
                "FundsReserved.v1",
                "TransferTeleported.v1",
                "TransferPosted.v2",
                "TransferPosted",
                ""
            })
    @DisplayName(
            "An event the stream does not read, of an unknown type or of another version, is ignored without a warning")
    void anEventTheStreamDoesNotReadIsIgnoredSilently(String type) {
        byte[] value = EventPayloads.encode(new FundsReserved(TRANSFER_ID, SENDER, RECIPIENT, "80.0000", "EUR"));

        listener.onTransferEvent(record(EVENT_ID.toString(), type, value));

        assertThat(relayed).isEmpty();
        assertThat(logs.list).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("unusableRecords")
    @DisplayName("A record that cannot be read, lacks a field or holds an unusable value is skipped with a warning")
    void anUnusableRecordIsSkippedWithAWarning(String id, String type, byte[] value, String reason) {
        listener.onTransferEvent(record(id, type, value));

        assertThat(relayed).isEmpty();
        assertThat(logs.list).hasSize(1);
        assertThat(logs.list.get(0).getLevel()).isEqualTo(Level.WARN);
        assertThat(logs.list.get(0).getMessage()).isEqualTo("activity stream skipped a record");
        // The cause, when there is one, is the last argument and is not a field.
        assertThat(Arrays.stream(logs.list.get(0).getArgumentArray())
                        .filter(argument -> argument != null && !(argument instanceof Throwable))
                        .map(Object::toString))
                .containsExactly(
                        "messaging.destination.name=payments.transfers",
                        "messaging.destination.partition.id=0",
                        "messaging.kafka.offset=7",
                        "reason=" + reason);
    }

    @Test
    @DisplayName("A record whose schema cannot be fetched is skipped with a warning")
    void aRecordOfASchemaTheRegistryDoesNotGiveIsSkippedWithAWarning() {
        AvroEventDecoder unreachable = mock(AvroEventDecoder.class);
        byte[] value = posted("80.0000", "EUR");
        when(unreachable.decode(value))
                .thenThrow(new SchemaRegistryUnavailableException(
                        "the schema registry does not answer", new IOException("connection refused")));

        new ActivityStreamListener(relayed::add, unreachable)
                .onTransferEvent(record(EVENT_ID.toString(), "TransferPosted.v1", value));

        assertThat(relayed).isEmpty();
        assertThat(logs.list).hasSize(1);
        assertThat(logs.list.get(0).getLevel()).isEqualTo(Level.WARN);
        assertThat(Arrays.stream(logs.list.get(0).getArgumentArray())
                        .filter(argument -> !(argument instanceof Throwable))
                        .map(Object::toString))
                .containsExactly(
                        "messaging.destination.name=payments.transfers",
                        "messaging.destination.partition.id=0",
                        "messaging.kafka.offset=7",
                        "reason=record is not readable");
    }
}
