package dev.treyer.sagapay.common.event;

import org.apache.avro.AvroRuntimeException;
import org.apache.avro.Schema;
import org.apache.avro.data.TimeConversions;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DecoderFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;

/**
 * Prints the event a row of the outbox holds, for an operator: the payload is read in hexadecimal
 * from the standard input, and its schema from the registry named by {@code SCHEMA_REGISTRY_URL}.
 */
public final class DecodeOutboxPayloadCommand {

    private static final String REGISTRY_URL_VARIABLE = "SCHEMA_REGISTRY_URL";
    private static final String BYTEA_PREFIX = "\\x";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private DecodeOutboxPayloadCommand() {}

    public static void main(String[] args) {
        System.exit(run(System.in, System.out, System.err, System.getenv()));
    }

    /** Returns the exit status. */
    static int run(InputStream in, PrintStream out, PrintStream err, Map<String, String> environment) {
        String url = environment.get(REGISTRY_URL_VARIABLE);
        if (url == null) {
            err.println(REGISTRY_URL_VARIABLE + " is not set");
            return 1;
        }
        URI registry;
        try {
            registry = URI.create(url);
        } catch (IllegalArgumentException e) {
            err.println(REGISTRY_URL_VARIABLE + " is not a URL: " + url);
            return 1;
        }
        try {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            byte[] payload = parseHex(text.startsWith(BYTEA_PREFIX) ? text.substring(BYTEA_PREFIX.length()) : text);
            out.println(decodeToJson(payload, new AvroSchemaRegistryClient(registry, TIMEOUT)));
            return 0;
        } catch (IOException | UnreadableEventException | SchemaRegistryUnavailableException e) {
            err.println(e.getMessage());
            return 1;
        }
    }

    private static byte[] parseHex(String text) {
        try {
            return HexFormat.of().parseHex(text);
        } catch (IllegalArgumentException e) {
            throw new UnreadableEventException("the input is not hexadecimal", e);
        }
    }

    private static String decodeToJson(byte[] payload, AvroSchemaRegistryClient registry) {
        int schemaId = AvroEventWireFormat.findSchemaId(payload)
                .orElseThrow(() -> new UnreadableEventException(AvroEventWireFormat.UNKNOWN_FORMAT));
        Schema schema = registry.findSchema(schemaId)
                .orElseThrow(() -> new UnreadableEventException("no schema has the identifier " + schemaId));
        GenericData data = new GenericData();
        data.addLogicalTypeConversion(new TimeConversions.TimestampMicrosConversion());
        BinaryDecoder decoder = DecoderFactory.get()
                .binaryDecoder(
                        payload,
                        AvroEventWireFormat.PREFIX_LENGTH,
                        payload.length - AvroEventWireFormat.PREFIX_LENGTH,
                        null);
        try {
            Object event = new GenericDatumReader<>(schema, schema, data).read(null, decoder);
            AvroEventWireFormat.requireEndOfValue(decoder);
            return data.toString(event);
        } catch (IOException | AvroRuntimeException | IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new UnreadableEventException("the value does not match schema " + schemaId, e);
        }
    }
}
