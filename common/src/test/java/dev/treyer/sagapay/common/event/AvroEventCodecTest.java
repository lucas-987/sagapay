package dev.treyer.sagapay.common.event;

import com.sun.net.httpserver.HttpServer;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.Schema;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class AvroEventCodecTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final UUID TRANSFER = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final UUID SENDER = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002");
    private static final UUID RECIPIENT = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");
    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:02:00.123456Z");
    private static final String RESERVED_SUBJECT = "dev.treyer.sagapay.transfer.v1.FundsReserved";
    private static final String POSTED_SUBJECT = "dev.treyer.sagapay.transfer.v1.TransferPosted";

    private static DeployedRegistry registry;

    @BeforeAll
    static void deploy() {
        registry = new DeployedRegistry();
        registry.registerPublishedSchemas();
    }

    @AfterAll
    static void stop() {
        registry.close();
    }

    private static DeployedRegistry deployedRegistry() {
        DeployedRegistry own = new DeployedRegistry();
        own.registerPublishedSchemas();
        return own;
    }

    private static AvroSchemaRegistryClient clientOf(DeployedRegistry deployed) {
        return new AvroSchemaRegistryClient(deployed.url(), TIMEOUT);
    }

    private static FundsReserved reserved() {
        return new FundsReserved(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR");
    }

    private static AvroEventEncoder encoderOn(AvroSchemaRegistryClient client) {
        return new AvroEventEncoder(client, List.of(FundsReserved.class, TransferBlocked.class));
    }

    private static AvroEventDecoder decoderOn(AvroSchemaRegistryClient client) {
        return new AvroEventDecoder(client, List.of(FundsReserved.class, TransferBlocked.class));
    }

    private static AvroEventEncoder encoder() {
        return encoderOn(clientOf(registry));
    }

    private static AvroEventDecoder decoder() {
        return decoderOn(clientOf(registry));
    }

    /** The marker byte, then the identifier of the schema on four bytes. */
    private static byte[] prefixed(int schemaId, byte... body) {
        return ByteBuffer.allocate(5 + body.length)
                .put((byte) 0)
                .putInt(schemaId)
                .put(body)
                .array();
    }

    static Stream<SpecificRecord> events() {
        return Stream.of(
                reserved(),
                new TransferBlocked(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR", DEADLINE),
                new TransferBlocked(TRANSFER, SENDER, RECIPIENT, "25.0000", "EUR", null));
    }

    @ParameterizedTest
    @MethodSource("events")
    void decodesTheEventItEncoded(SpecificRecord event) {
        assertThat(decoder().decode(encoder().encode(event))).isEqualTo(event);
    }

    @Test
    void writesTheMarkerTheSchemaIdentifierAndTheBinaryRecord() {
        byte[] bytes = encoder().encode(new FundsReserved(TRANSFER, SENDER, RECIPIENT, "1", "EUR"));

        assertThat(Arrays.copyOf(bytes, 5)).isEqualTo(prefixed(registry.confluentId(RESERVED_SUBJECT)));
        // A string is its length, zigzag encoded, then its characters.
        assertThat(HexFormat.of().formatHex(bytes, bytes.length - 6, bytes.length))
                .isEqualTo("023106455552");
    }

    @Test
    void encodesAndDecodesWithoutTheRegistryOnceBuilt() {
        TransferBlocked blocked = new TransferBlocked(TRANSFER, SENDER, RECIPIENT, "1", "EUR", DEADLINE);
        // Its reason is an enum, a named type of its own, which the serializers cache apart from the record.
        TransferFailed failed =
                new TransferFailed(TRANSFER, SENDER, RECIPIENT, "1", "EUR", FailureReason.INSUFFICIENT_FUNDS);
        List<Class<? extends SpecificRecord>> records =
                List.of(FundsReserved.class, TransferBlocked.class, TransferFailed.class);
        try (DeployedRegistry own = deployedRegistry()) {
            AvroEventEncoder encoder = new AvroEventEncoder(clientOf(own), records);
            AvroEventDecoder decoder = new AvroEventDecoder(clientOf(own), records);

            own.stop();

            assertThat(decoder.decode(encoder.encode(reserved()))).isEqualTo(reserved());
            assertThat(decoder.decode(encoder.encode(blocked))).isEqualTo(blocked);
            assertThat(decoder.decode(encoder.encode(failed))).isEqualTo(failed);
        }
    }

    @Test
    void isNotBuiltWhenTheRegistryDoesNotAnswer() {
        // Nothing listens on the port reserved for discarding.
        AvroSchemaRegistryClient client =
                new AvroSchemaRegistryClient(URI.create("http://127.0.0.1:9/apis/registry/v3"), TIMEOUT);

        assertThatThrownBy(() -> encoderOn(client))
                .isInstanceOf(SchemaRegistryUnavailableException.class)
                .hasMessage("the schema registry does not answer");
        assertThatThrownBy(() -> decoderOn(client))
                .isInstanceOf(SchemaRegistryUnavailableException.class)
                .hasMessage("the schema registry does not answer");
    }

    @Test
    void givesUpOnARegistryThatStaysSilentAfterTheTimeout() throws IOException {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(
                    URI.create("http://127.0.0.1:" + silent.getLocalPort() + "/apis/registry/v3"),
                    Duration.ofMillis(200));

            assertTimeoutPreemptively(
                    Duration.ofSeconds(10),
                    () -> assertThatThrownBy(() -> encoderOn(client))
                            .isInstanceOf(SchemaRegistryUnavailableException.class)
                            .hasMessage("the schema registry does not answer"));
        }
    }

    @Test
    void treatsAnErrorAnswerAsNoAnswer() throws IOException {
        HttpServer failing = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        failing.createContext("/", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        failing.start();
        try {
            AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(
                    URI.create("http://127.0.0.1:" + failing.getAddress().getPort() + "/apis/registry/v3"), TIMEOUT);

            assertThatThrownBy(() -> encoderOn(client))
                    .isInstanceOf(SchemaRegistryUnavailableException.class)
                    .hasMessage("the schema registry does not answer");
        } finally {
            failing.stop(0);
        }
    }

    @Test
    void isNotBuiltWhenASchemaIsNotRegisteredAndRegistersNone() {
        try (DeployedRegistry empty = new DeployedRegistry()) {
            AvroSchemaRegistryClient client = clientOf(empty);

            assertThatThrownBy(() -> new AvroEventEncoder(client, List.of(TransferPosted.class)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("the schema of subject " + POSTED_SUBJECT + " is not registered");
            assertThat(empty.versionCount()).isZero();
        }
    }

    @Test
    void refusesARecordThatDoesNotMatchItsSchema() {
        FundsReserved withoutCurrency = reserved();
        withoutCurrency.setCurrency(null);
        AvroEventEncoder encoder = encoder();

        assertThatThrownBy(() -> encoder.encode(withoutCurrency))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("currency");
    }

    @Test
    void refusesARecordWhoseSchemaItDidNotLoad() {
        AvroEventEncoder encoder = encoder();
        TransferPosted posted = new TransferPosted(TRANSFER, SENDER, RECIPIENT, "1", "EUR");

        assertThatThrownBy(() -> encoder.encode(posted))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no schema was loaded for dev.treyer.sagapay.transfer.v1.TransferPosted");
    }

    static Stream<Arguments> bytesInAnotherFormat() {
        return Stream.of(
                Arguments.argumentSet("no value", (Object) null),
                Arguments.argumentSet("empty", (Object) new byte[0]),
                Arguments.argumentSet("shorter than the prefix", (Object) new byte[] {0, 0, 0, 1}),
                Arguments.argumentSet("JSON", (Object) "{\"id\":1}".getBytes(StandardCharsets.UTF_8)));
    }

    @ParameterizedTest
    @MethodSource("bytesInAnotherFormat")
    void refusesBytesThatAreNotInTheMessageFormat(byte[] bytes) {
        AvroEventDecoder decoder = decoder();

        assertThatThrownBy(() -> decoder.decode(bytes))
                .isInstanceOf(UnreadableEventException.class)
                .hasMessage("the value is not in the message format of the schema registry");
    }

    @Test
    void refusesAnUnknownSchemaIdentifier() {
        AvroEventDecoder decoder = decoder();

        assertThatThrownBy(() -> decoder.decode(prefixed(999_999)))
                .isInstanceOf(UnreadableEventException.class)
                .hasMessage("no schema has the identifier 999999");
    }

    @Test
    void refusesARecordItDoesNotRead() {
        int postedId = registry.confluentId(POSTED_SUBJECT);
        AvroEventDecoder decoder = decoder();

        assertThatThrownBy(() -> decoder.decode(prefixed(postedId)))
                .isInstanceOf(UnreadableEventException.class)
                .hasMessage("the value is a " + POSTED_SUBJECT + ", which is not read here");
    }

    @Test
    void refusesARecordCutShort() {
        byte[] bytes = encoder().encode(reserved());
        AvroEventDecoder decoder = decoder();

        assertThatThrownBy(() -> decoder.decode(Arrays.copyOf(bytes, bytes.length - 1)))
                .isInstanceOf(UnreadableEventException.class)
                .hasMessage("the value does not match schema " + registry.confluentId(RESERVED_SUBJECT));
    }

    @Test
    void refusesBytesLeftAfterTheRecord() {
        byte[] bytes = encoder().encode(reserved());
        AvroEventDecoder decoder = decoder();

        assertThatThrownBy(() -> decoder.decode(Arrays.copyOf(bytes, bytes.length + 1)))
                .isInstanceOf(UnreadableEventException.class)
                .hasMessage("bytes are left after the record");
    }

    @Test
    void keepsItsOwnSchemaBesideAnotherVersionAndReadsTheRecordsOfThatVersion() {
        Schema newer = NewerSchemas.withFirstField(
                AvroSchemaFileDatumProvider.readSchemaFile(FundsReserved.class),
                new Schema.Field("note", Schema.create(Schema.Type.STRING), null, (Object) ""));
        try (DeployedRegistry own = deployedRegistry()) {
            int currentId = own.confluentId(RESERVED_SUBJECT);
            AvroEventDecoder decoder = decoderOn(clientOf(own));
            int newerId = own.register(RESERVED_SUBJECT, newer.toString());
            byte[] current = encoderOn(clientOf(own)).encode(reserved());
            byte[] body = Arrays.copyOfRange(current, 5, current.length);
            // The new first field, the string "hi", then the fields both versions have.
            byte[] written = ByteBuffer.allocate(3 + body.length)
                    .put(new byte[] {4, 'h', 'i'})
                    .put(body)
                    .array();

            assertThat(Arrays.copyOf(current, 5)).isEqualTo(prefixed(currentId));
            assertThat(decoder.decode(prefixed(newerId, written))).isEqualTo(reserved());
        }
    }

    @Test
    void failsForAnUnknownSchemaWhileTheRegistryDoesNotAnswer() {
        try (DeployedRegistry own = deployedRegistry()) {
            AvroEventDecoder decoder = decoderOn(clientOf(own));
            own.stop();

            assertThatThrownBy(() -> decoder.decode(prefixed(999_999)))
                    .isInstanceOf(SchemaRegistryUnavailableException.class)
                    .hasMessage("the schema registry does not answer");
        }
    }

    @Test
    void refusesASchemaOfTheRegistryThatIsNotAvro() {
        int id = registry.registerJsonSchema(
                "not.avro", "{\"$schema\": \"https://json-schema.org/draft/2020-12/schema\", \"type\": \"object\"}");
        AvroEventDecoder decoder = decoder();

        assertThatThrownBy(() -> decoder.decode(prefixed(id)))
                .isInstanceOf(UnreadableEventException.class)
                .hasMessage("schema " + id + " of the registry is not an Avro schema");
    }
}
