package dev.treyer.sagapay.contracts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EventsAsyncApiTest {

    private static final String DOCUMENT = "asyncapi/events.asyncapi.yaml";

    private static final Map<String, Object> DOC = load();

    @Test
    void describesExactlyTheTwoKafkaTopics() {
        Map<String, Object> channels = map(DOC, "channels");

        assertThat(channels.keySet()).containsExactly("payments.transfers", "payments.fraud.results");
        assertThat(map(channels, "payments.transfers").get("address")).isEqualTo("payments.transfers");
        assertThat(map(channels, "payments.fraud.results").get("address")).isEqualTo("payments.fraud.results");
    }

    @Test
    void usesKafkaAsTheOnlyProtocol() {
        Map<String, Object> servers = map(DOC, "servers");

        assertThat(servers.keySet()).containsExactly("kafka");
        assertThat(map(servers, "kafka").get("protocol")).isEqualTo("kafka");
    }

    @Test
    void transfersTopicCarriesTheFiveEventTypes() {
        assertThat(map(map(map(DOC, "channels"), "payments.transfers"), "messages")
                        .keySet())
                .containsExactly(
                        "TransferInitiated", "FundsReserved", "TransferPosted", "TransferBlocked", "TransferFailed");
    }

    @Test
    void fraudResultsTopicCarriesTheTwoResultTypes() {
        assertThat(map(map(map(DOC, "channels"), "payments.fraud.results"), "messages")
                        .keySet())
                .containsExactly("TransferCleared", "TransferFlagged");
    }

    @Test
    void theFiveOperationsSendOrReceiveOnTheirChannel() {
        Map<String, String> actionAndChannelByOperation = new LinkedHashMap<>();
        map(DOC, "operations").forEach((name, operation) -> {
            Map<String, Object> op = castMap(operation);
            actionAndChannelByOperation.put(
                    name, op.get("action") + " " + map(op, "channel").get("$ref"));
        });

        assertThat(actionAndChannelByOperation)
                .isEqualTo(Map.of(
                        "publishTransferEvents", "send #/channels/payments.transfers",
                        "screenTransfers", "receive #/channels/payments.transfers",
                        "streamTransferActivity", "receive #/channels/payments.transfers",
                        "publishFraudResults", "send #/channels/payments.fraud.results",
                        "applyFraudResults", "receive #/channels/payments.fraud.results"));
    }

    @ParameterizedTest(name = "{0} is sent as its Avro record under the type {0}.v1")
    @CsvSource({
        "TransferInitiated, TransferEventHeaders",
        "FundsReserved, TransferEventHeaders",
        "TransferPosted, TransferEventHeaders",
        "TransferBlocked, TransferEventHeaders",
        "TransferFailed, TransferEventHeaders",
        "TransferCleared, FraudResultEventHeaders",
        "TransferFlagged, FraudResultEventHeaders"
    })
    void aMessageIsItsRecordUnderItsHeaders(String message, String headers) {
        Map<String, Object> described = map(map(map(DOC, "components"), "messages"), message);

        assertThat(described.get("contentType")).isEqualTo("avro/binary");
        assertThat(map(described, "payload"))
                .isEqualTo(Map.of(
                        "schemaFormat",
                        "application/vnd.apache.avro;version=1.9.0",
                        "schema",
                        Map.of("$ref", "../avro/" + message + ".avsc")));
        assertThat((List<?>) map(described, "headers").get("allOf"))
                .isEqualTo(List.of(
                        Map.of("$ref", "#/components/schemas/" + headers),
                        Map.of("properties", Map.of("ce_type", Map.of("const", message + ".v1")))));
    }

    @Test
    void theHeadersEveryEventCarriesAreItsCloudEventsAttributes() {
        assertThat(schema("CloudEventHeaders").get("required"))
                .isEqualTo(List.of("ce_specversion", "ce_id", "ce_source", "ce_type", "ce_subject", "ce_time"));
        assertThat(map(schema("CloudEventHeaders"), "properties").keySet())
                .containsExactly("ce_specversion", "ce_id", "ce_type", "ce_subject", "ce_time", "traceparent");
        // Debezium publishes the header of an empty column with no value.
        assertThat(map(map(schema("CloudEventHeaders"), "properties"), "traceparent")
                        .get("type"))
                .isEqualTo(List.of("string", "null"));
    }

    @ParameterizedTest(name = "{0} adds the source {1} to the headers of every event")
    @CsvSource({"TransferEventHeaders, transfer-orchestrator", "FraudResultEventHeaders, fraud-detection-service"})
    void theHeadersOfATopicNameTheirSource(String headers, String source) {
        assertThat(schema(headers).get("allOf"))
                .isEqualTo(List.of(
                        Map.of("$ref", "#/components/schemas/CloudEventHeaders"),
                        Map.of("properties", Map.of("ce_source", Map.of("const", source)))));
    }

    private static Map<String, Object> schema(String name) {
        return map(map(map(DOC, "components"), "schemas"), name);
    }

    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        return castMap(parent.get(key));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> load() {
        try (InputStream in = EventsAsyncApiTest.class.getClassLoader().getResourceAsStream(DOCUMENT)) {
            assertThat(in).as(DOCUMENT).isNotNull();
            return new Yaml().load(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
