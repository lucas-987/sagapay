package dev.treyer.sagapay.contracts;

import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.SchemaParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The Avro schemas against the topics of the AsyncAPI document and the names ADR 0033 gives them. */
class EventSchemasTest {

    private static final Map<String, String> NAMESPACE_BY_TOPIC = Map.of(
            "payments.transfers", "dev.treyer.sagapay.transfer.v1",
            "payments.fraud.results", "dev.treyer.sagapay.fraud.v1");

    @Test
    void eachEventOfATopicHasARecordOfItsNameAndNoOtherRecordExists() {
        Map<String, String> expected = new TreeMap<>();
        map(document(), "channels")
                .forEach((topic, channel) -> map(cast(channel), "messages")
                        .keySet()
                        .forEach(event -> expected.put(event + ".avsc", NAMESPACE_BY_TOPIC.get(topic) + "." + event)));

        Map<String, String> actual = new TreeMap<>();
        try (Stream<Path> files = Files.list(schemaDirectory())) {
            files.forEach(file ->
                    actual.put(file.getFileName().toString(), parse(file).getFullName()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        assertThat(expected).hasSize(7);
        assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} holds the fields {1}")
    @CsvSource(
            delimiter = '|',
            value = {
                "TransferInitiated | transferId,senderId,recipientId,amount,currency",
                "FundsReserved     | transferId,senderId,recipientId,amount,currency",
                "TransferPosted    | transferId,senderId,recipientId,amount,currency",
                "TransferBlocked   | transferId,senderId,recipientId,amount,currency,confirmationDeadline",
                "TransferFailed    | transferId,senderId,recipientId,amount,currency,reason",
                "TransferCleared   | transferId,senderId,score,reasons,modelVersion,ts",
                "TransferFlagged   | transferId,senderId,score,reasons,modelVersion,ts"
            })
    void recordHoldsTheFieldsOfItsEvent(String event, String fields) {
        assertThat(schema(event).getFields()).extracting(Schema.Field::name).containsExactly(fields.split(","));
    }

    @ParameterizedTest(name = "{0} writes its amount as a string next to its currency")
    @CsvSource({"TransferInitiated", "FundsReserved", "TransferPosted", "TransferBlocked", "TransferFailed"})
    void amountIsADecimalStringNextToItsCurrency(String event) {
        Schema record = schema(event);

        assertThat(record.getField("amount").schema().getType()).isEqualTo(Schema.Type.STRING);
        assertThat(record.getField("currency").schema().getType()).isEqualTo(Schema.Type.STRING);
        assertThat(record.getField("currency").pos())
                .isEqualTo(record.getField("amount").pos() + 1);
    }

    @ParameterizedTest(name = "{1} of {0} is absent by default")
    @CsvSource({"TransferBlocked, confirmationDeadline, LONG", "TransferFailed, reason, ENUM"})
    void optionalFieldDefaultsToAbsent(String event, String name, Schema.Type type) {
        Schema.Field field = schema(event).getField(name);

        assertThat(field.schema().getTypes()).extracting(Schema::getType).containsExactly(Schema.Type.NULL, type);
        assertThat(field.defaultVal()).isEqualTo(org.apache.avro.JsonProperties.NULL_VALUE);
    }

    @ParameterizedTest(name = "{1} of {0} is an instant to the microsecond")
    @CsvSource({"TransferBlocked, confirmationDeadline", "TransferCleared, ts", "TransferFlagged, ts"})
    void instantIsATimestampInMicroseconds(String event, String name) {
        Schema field = schema(event).getField(name).schema();
        Schema value = field.isUnion() ? field.getTypes().get(1) : field;

        assertThat(value.getLogicalType()).isEqualTo(LogicalTypes.timestampMicros());
    }

    // The default is what a consumer on an older schema reads in place of a symbol it does not know.
    @ParameterizedTest(name = "{1} of {0} is one of {2}, UNKNOWN by default")
    @CsvSource(
            delimiter = '|',
            value = {
                "TransferFailed  | reason  | UNKNOWN,INSUFFICIENT_FUNDS,RESERVE_REJECTED,POST_REJECTED,SCREENING_TIMEOUT,VERIFICATION_EXPIRED",
                "TransferCleared | reasons | UNKNOWN,VELOCITY,NEW_RECIPIENT,AMOUNT_ROUND",
                "TransferFlagged | reasons | UNKNOWN,VELOCITY,NEW_RECIPIENT,AMOUNT_ROUND"
            })
    void enumHoldsItsSymbolsAndADefault(String event, String name, String symbols) {
        Schema enumeration = enumerationOf(schema(event).getField(name).schema());

        assertThat(enumeration.getEnumSymbols()).containsExactly(symbols.split(","));
        assertThat(enumeration.getEnumDefault()).isEqualTo("UNKNOWN");
    }

    // The enum of a field is its type, the items of its list or the other side of its union with null.
    private static Schema enumerationOf(Schema field) {
        return switch (field.getType()) {
            case ARRAY -> enumerationOf(field.getElementType());
            case UNION -> enumerationOf(field.getTypes().get(1));
            default -> field;
        };
    }

    private static Schema schema(String event) {
        return parse(schemaDirectory().resolve(event + ".avsc"));
    }

    private static Schema parse(Path file) {
        try {
            return new SchemaParser().parse(file).mainSchema();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path schemaDirectory() {
        try {
            return Path.of(EventSchemasTest.class.getResource("/avro").toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> document() {
        try (InputStream in = EventSchemasTest.class.getResourceAsStream("/asyncapi/events.asyncapi.yaml")) {
            return new Yaml().load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        return cast(parent.get(key));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }
}
