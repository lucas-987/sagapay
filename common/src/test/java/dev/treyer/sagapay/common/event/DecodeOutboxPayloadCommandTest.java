package dev.treyer.sagapay.common.event;

import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class DecodeOutboxPayloadCommandTest {

    private static DeployedRegistry registry;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeAll
    static void deploy() {
        registry = new DeployedRegistry();
        registry.registerPublishedSchemas();
    }

    @AfterAll
    static void stop() {
        registry.close();
    }

    private static final String PRINTED_EVENT = "{\"transferId\": \"0a1b2c3d-0000-4000-8000-000000000001\", "
            + "\"senderId\": \"0a1b2c3d-0000-4000-8000-000000000002\", "
            + "\"recipientId\": \"0a1b2c3d-0000-4000-8000-000000000003\", "
            + "\"amount\": \"25.0000\", \"currency\": \"EUR\", "
            + "\"confirmationDeadline\": \"2026-12-01T10:02:00.123456Z\"}";

    private static String encodedEvent() {
        AvroEventEncoder encoder = new AvroEventEncoder(
                new AvroSchemaRegistryClient(registry.url(), Duration.ofSeconds(5)), List.of(TransferBlocked.class));
        return HexFormat.of()
                .formatHex(encoder.encode(new TransferBlocked(
                        UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001"),
                        UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
                        UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003"),
                        "25.0000",
                        "EUR",
                        Instant.parse("2026-12-01T10:02:00.123456Z"))));
    }

    private int run(String input, Map<String, String> environment) {
        return DecodeOutboxPayloadCommand.run(
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                environment);
    }

    private Map<String, String> environment() {
        return Map.of("SCHEMA_REGISTRY_URL", registry.url().toString());
    }

    @Test
    void theHexadecimalPayloadOfARowIsPrintedAsTheFieldsOfItsEvent() {
        assertThat(run(encodedEvent() + "\n", environment())).isZero();

        assertThat(out.toString(StandardCharsets.UTF_8).strip()).isEqualTo(PRINTED_EVENT);
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void thePrefixPostgresqlPutsBeforeBytesIsAccepted() {
        assertThat(run("\\x" + encodedEvent(), environment())).isZero();

        assertThat(out.toString(StandardCharsets.UTF_8).strip()).isEqualTo(PRINTED_EVENT);
    }

    static Stream<Arguments> unusableInputs() {
        return Stream.of(
                Arguments.argumentSet("no input", "", "the value is not in the message format of the schema registry"),
                Arguments.argumentSet("not hexadecimal", "zz", "the input is not hexadecimal"),
                Arguments.argumentSet(
                        "a JSON value", "7b7d", "the value is not in the message format of the schema registry"),
                Arguments.argumentSet("an unknown schema", "00000f423f02", "no schema has the identifier 999999"));
    }

    @ParameterizedTest
    @MethodSource("unusableInputs")
    void aPayloadThatCannotBeReadIsReportedOnTheErrorStream(String input, String message) {
        assertThat(run(input, environment())).isEqualTo(1);

        assertThat(err.toString(StandardCharsets.UTF_8).strip()).isEqualTo(message);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void aTruncatedRecordIsReportedOnTheErrorStream() {
        int id = registry.confluentId("dev.treyer.sagapay.transfer.v1.TransferBlocked");

        assertThat(run("00%08x02".formatted(id), environment())).isEqualTo(1);

        assertThat(err.toString(StandardCharsets.UTF_8).strip()).isEqualTo("the value does not match schema " + id);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void aPayloadWithBytesAfterItsRecordIsReportedOnTheErrorStream() {
        assertThat(run(encodedEvent() + "00", environment())).isEqualTo(1);

        assertThat(err.toString(StandardCharsets.UTF_8).strip()).isEqualTo("bytes are left after the record");
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void aRegistryThatDoesNotAnswerIsReportedOnTheErrorStream() {
        // Nothing listens on the port reserved for discarding.
        assertThat(run("000000000100", Map.of("SCHEMA_REGISTRY_URL", "http://127.0.0.1:9/apis/registry/v3")))
                .isEqualTo(1);

        assertThat(err.toString(StandardCharsets.UTF_8).strip()).isEqualTo("the schema registry does not answer");
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void anAddressThatIsNotAUrlIsReportedOnTheErrorStream() {
        assertThat(run("00", Map.of("SCHEMA_REGISTRY_URL", "http://no host"))).isEqualTo(1);

        assertThat(err.toString(StandardCharsets.UTF_8).strip())
                .isEqualTo("SCHEMA_REGISTRY_URL is not a URL: http://no host");
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void theRegistryIsNamedByTheVariableTheServicesRead() {
        assertThat(run("00", Map.of())).isEqualTo(1);

        assertThat(err.toString(StandardCharsets.UTF_8).strip()).isEqualTo("SCHEMA_REGISTRY_URL is not set");
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }
}
