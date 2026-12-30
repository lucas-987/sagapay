package dev.treyer.sagapay.common.event;

import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.Conversions;
import org.apache.avro.Schema;
import org.apache.avro.data.TimeConversions;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificData;
import org.apache.avro.specific.SpecificDatumWriter;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the encoder and the decoder, on the registry's own serializers, write and read against the
 * registry of a deployment: Confluent's
 * message format, with the identifiers the registration step gave the schemas, registering nothing.
 */
class RegistrySerdesTest {

    private static final UUID TRANSFER = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final UUID SENDER = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002");
    private static final UUID RECIPIENT = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");
    private static final Instant TIME = Instant.parse("2026-12-01T10:02:00.123456Z");

    private static DeployedRegistry registry;

    @BeforeAll
    static void deploy() {
        registry = new DeployedRegistry();
        // Two subjects with one content, so that the identifier of a content and the identifier of a
        // version stop being the same number: only one of them is what Confluent's API calls the id.
        String filler = "{\"type\":\"record\",\"name\":\"Filler\",\"fields\":[]}";
        registry.register("filler.one", filler);
        registry.register("filler.two", filler);
        registry.registerPublishedSchemas();
    }

    @AfterAll
    static void stop() {
        registry.close();
    }

    static Stream<SpecificRecord> events() {
        return Stream.of(
                new TransferInitiated(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR"),
                new FundsReserved(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR"),
                new TransferPosted(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR"),
                new TransferBlocked(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR", TIME),
                new TransferFailed(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR", FailureReason.INSUFFICIENT_FUNDS),
                new TransferCleared(TRANSFER, SENDER, 0.25, List.of(), "rules-v1", TIME),
                new TransferFlagged(TRANSFER, SENDER, 0.75, List.of(ScreeningRule.NEW_RECIPIENT), "rules-v1", TIME));
    }

    @ParameterizedTest
    @MethodSource("events")
    void writesAndReadsConfluentsMessageFormat(SpecificRecord event) throws IOException {
        int versions = registry.versionCount();
        int id = registry.confluentId(event.getSchema().getFullName());
        AvroSchemaRegistryClient client = clientOf(registry);
        List<Class<? extends SpecificRecord>> records = List.of(event.getClass());

        byte[] written = new AvroEventEncoder(client, records).encode(event);

        assertThat(written).isEqualTo(confluentMessage(id, event));
        assertThat(new AvroEventDecoder(client, records).decode(confluentMessage(id, event)))
                .isEqualTo(event);
        assertThat(registry.versionCount()).isEqualTo(versions);
    }

    static Stream<Arguments> recordsWithASymbolAddedLater() {
        return Stream.of(
                Arguments.argumentSet(
                        "the reason of a failure",
                        new TransferFailed(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR", FailureReason.UNKNOWN),
                        "reason",
                        "ACCOUNT_CLOSED"),
                Arguments.argumentSet(
                        "a rule of a cleared transfer",
                        new TransferCleared(TRANSFER, SENDER, 0.25, List.of(ScreeningRule.UNKNOWN), "rules-v1", TIME),
                        "reasons",
                        "NEW_COUNTRY"),
                Arguments.argumentSet(
                        "a rule of a flagged transfer",
                        new TransferFlagged(TRANSFER, SENDER, 0.75, List.of(ScreeningRule.UNKNOWN), "rules-v1", TIME),
                        "reasons",
                        "NEW_COUNTRY"));
    }

    @ParameterizedTest
    @MethodSource("recordsWithASymbolAddedLater")
    void readsASymbolAddedAfterItsSchemaAsUnknown(SpecificRecord expected, String field, String addedSymbol)
            throws IOException {
        Schema published = AvroSchemaFileDatumProvider.readSchemaFile(expected.getClass());
        Schema newer = NewerSchemas.withSymbol(published, field, addedSymbol);
        // A registry of its own: the newer version would become the latest one other tests read.
        try (DeployedRegistry own = new DeployedRegistry()) {
            own.registerPublishedSchemas();
            AvroEventDecoder decoder = new AvroEventDecoder(clientOf(own), List.of(expected.getClass()));
            int id = own.register(newer.getFullName(), newer.toString());

            SpecificRecord read = decoder.decode(writtenWith(newer, id, expected, field, addedSymbol));

            assertThat(read).isEqualTo(expected);
        }
    }

    /**
     * The record as a producer on the newer schema writes it: {@code expected} with the added symbol
     * in the field.
     */
    private static byte[] writtenWith(Schema newer, int id, SpecificRecord expected, String field, String addedSymbol)
            throws IOException {
        GenericData data = new GenericData();
        data.addLogicalTypeConversion(new Conversions.UUIDConversion());
        data.addLogicalTypeConversion(new TimeConversions.TimestampMicrosConversion());
        GenericData.Record event = new GenericData.Record(newer);
        for (Schema.Field published : expected.getSchema().getFields()) {
            event.put(published.name(), expected.get(published.pos()));
        }
        Schema type = newer.getField(field).schema();
        if (type.getType() == Schema.Type.UNION) {
            event.put(field, new GenericData.EnumSymbol(type.getTypes().get(1), addedSymbol));
        } else {
            event.put(
                    field,
                    new GenericData.Array<>(
                            type, List.of(new GenericData.EnumSymbol(type.getElementType(), addedSymbol))));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(0);
        bytes.write(ByteBuffer.allocate(Integer.BYTES).putInt(id).array());
        new GenericDatumWriter<GenericData.Record>(newer, data)
                .write(event, EncoderFactory.get().directBinaryEncoder(bytes, null));
        return bytes.toByteArray();
    }

    private static AvroSchemaRegistryClient clientOf(DeployedRegistry deployed) {
        return new AvroSchemaRegistryClient(deployed.url(), Duration.ofSeconds(5));
    }

    /** A zero byte, the identifier of the schema on four bytes, then the record in Avro's binary encoding. */
    private static byte[] confluentMessage(int id, SpecificRecord record) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(0);
        bytes.write(ByteBuffer.allocate(Integer.BYTES).putInt(id).array());
        BinaryEncoder encoder = EncoderFactory.get().directBinaryEncoder(bytes, null);
        new SpecificDatumWriter<SpecificRecord>(record.getSchema(), SpecificData.getForClass(record.getClass()))
                .write(record, encoder);
        return bytes.toByteArray();
    }
}
