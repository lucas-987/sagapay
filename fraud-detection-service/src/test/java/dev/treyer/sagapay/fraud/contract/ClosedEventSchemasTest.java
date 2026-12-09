package dev.treyer.sagapay.fraud.contract;

import com.networknt.schema.Error;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class ClosedEventSchemasTest {

    private static final ClosedEventSchemas SCHEMAS = ClosedEventSchemas.load();

    private static final String IDS = "\"transferId\":\"44444444-4444-4444-4444-444444444444\","
            + "\"senderId\":\"11111111-1111-1111-1111-111111111111\"";

    private static List<Error> errorsOf(String messageName, String data) {
        return SCHEMAS.validateData(messageName, data);
    }

    private static List<Error> errorsOf(ClosedEventSchemas schemas, String data) {
        return schemas.validateData("Sample", data);
    }

    /** A document holding one message, {@code Sample}, whose data is {@code SampleData}. */
    private static ClosedEventSchemas sampleDocument(Map<String, Object> schemas) {
        return new ClosedEventSchemas(Map.of(
                "components",
                Map.of(
                        "messages",
                        Map.of(
                                "Sample",
                                Map.of(
                                        "payload",
                                        Map.of(
                                                "allOf",
                                                List.of(Map.of(
                                                        "properties",
                                                        Map.of(
                                                                "data",
                                                                Map.of("$ref", "#/components/schemas/SampleData"))))))),
                        "schemas",
                        schemas)));
    }

    private static List<Object> keywordPropertyAndLocation(List<Error> errors) {
        return errors.stream()
                .map(error -> (Object) tuple(
                        error.getKeyword(),
                        error.getProperty(),
                        error.getInstanceLocation().toString()))
                .toList();
    }

    @Test
    @DisplayName("A flagged result with every field of its contract passes")
    void aPayloadAsTheContractDeclaresItPasses() {
        assertThat(errorsOf(
                        "TransferFlagged",
                        "{" + IDS + ",\"decision\":\"FLAGGED\",\"score\":0.70,"
                                + "\"reasons\":[\"NEW_RECIPIENT\",\"AMOUNT_ROUND\"],\"modelVersion\":\"rules-v1\","
                                + "\"ts\":\"2026-03-01T10:15:30Z\"}"))
                .isEmpty();
    }

    @Test
    @DisplayName("A field the contract does not declare fails, though the contract leaves its objects open")
    void anAddedFieldFails() {
        assertThat(keywordPropertyAndLocation(errorsOf(
                        "TransferCleared",
                        "{" + IDS + ",\"decision\":\"CLEARED\",\"score\":0,\"reasons\":[],"
                                + "\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30Z\",\"note\":\"x\"}")))
                .containsExactly(tuple("additionalProperties", "note", ""));
    }

    @Test
    @DisplayName("A required field left out fails")
    void aDroppedFieldFails() {
        assertThat(keywordPropertyAndLocation(errorsOf(
                        "TransferCleared",
                        "{" + IDS + ",\"decision\":\"CLEARED\",\"score\":0,\"reasons\":[],"
                                + "\"ts\":\"2026-03-01T10:15:30Z\"}")))
                .containsExactly(tuple("required", "modelVersion", ""));
    }

    @Test
    @DisplayName("A renamed field fails twice: the new name is undeclared and the contract's name is missing")
    void aRenamedFieldFails() {
        assertThat(keywordPropertyAndLocation(errorsOf(
                        "TransferFlagged",
                        "{" + IDS + ",\"decision\":\"FLAGGED\",\"score\":0.70,\"reason\":[\"VELOCITY\"],"
                                + "\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30Z\"}")))
                .containsExactlyInAnyOrder(
                        tuple("required", "reasons", ""), tuple("additionalProperties", "reason", ""));
    }

    @Test
    @DisplayName("A reason outside the contract's list fails at its place in the list")
    void aReasonOutsideTheContractFails() {
        assertThat(keywordPropertyAndLocation(errorsOf(
                        "TransferFlagged",
                        "{" + IDS + ",\"decision\":\"FLAGGED\",\"score\":0.70,\"reasons\":[\"VELOCITY\",\"COUNTRY\"],"
                                + "\"modelVersion\":\"rules-v1\",\"ts\":\"2026-03-01T10:15:30Z\"}")))
                .containsExactly(tuple("enum", null, "/reasons/1"));
    }

    @Test
    @DisplayName("A field whose value is not in the form its contract declares fails")
    void aFieldInTheWrongFormFails() {
        assertThat(keywordPropertyAndLocation(errorsOf(
                        "TransferCleared",
                        "{" + IDS + ",\"decision\":\"CLEARED\",\"score\":0,\"reasons\":[],"
                                + "\"modelVersion\":\"rules-v1\",\"ts\":\"1772360130000\"}")))
                .containsExactly(tuple("format", null, "/ts"));
    }

    @Test
    @DisplayName("A message the contract does not declare is refused")
    void anUnknownMessageIsRefused() {
        assertThatThrownBy(() -> errorsOf("TransferRefunded", "{}"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no message TransferRefunded");
    }

    @Test
    @DisplayName("An object inside a list is closed too: a field it does not declare fails")
    void anObjectInsideAListIsClosed() {
        ClosedEventSchemas schemas = sampleDocument(Map.of(
                "SampleData",
                Map.of(
                        "type",
                        "object",
                        "properties",
                        Map.of(
                                "lines",
                                Map.of(
                                        "type",
                                        "array",
                                        "items",
                                        Map.of(
                                                "type",
                                                "object",
                                                "properties",
                                                Map.of("amount", Map.of("type", "string"))))))));

        assertThat(keywordPropertyAndLocation(
                        errorsOf(schemas, "{\"lines\":[{\"amount\":\"1\"},{\"amount\":\"2\",\"note\":\"x\"}]}")))
                .containsExactly(tuple("additionalProperties", "note", "/lines/1"));
    }

    @Test
    @DisplayName("The parts of an allOf are merged before closing: the fields of each are accepted, no other")
    void thePartsOfAnAllOfAreMergedBeforeClosing() {
        ClosedEventSchemas schemas = sampleDocument(Map.of(
                "BaseData",
                Map.of(
                        "type",
                        "object",
                        "required",
                        List.of("id"),
                        "properties",
                        Map.of("id", Map.of("type", "string"))),
                "SampleData",
                Map.of(
                        "allOf",
                        List.of(
                                Map.of("$ref", "#/components/schemas/BaseData"),
                                Map.of(
                                        "type",
                                        "object",
                                        "required",
                                        List.of("extra"),
                                        "properties",
                                        Map.of("extra", Map.of("type", "string")))))));

        assertThat(keywordPropertyAndLocation(errorsOf(schemas, "{\"id\":\"a\",\"extra\":\"b\",\"note\":\"c\"}")))
                .containsExactly(tuple("additionalProperties", "note", ""));
    }

    @Test
    @DisplayName("A message without data is refused, since an absent schema would accept anything")
    void aMessageWithoutDataIsRefused() {
        ClosedEventSchemas schemas = new ClosedEventSchemas(Map.of(
                "components",
                Map.of(
                        "messages",
                        Map.of(
                                "Sample",
                                Map.of("payload", Map.of("allOf", List.of(Map.of("properties", Map.of()))))))));

        assertThatThrownBy(() -> errorsOf(schemas, "{}"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("message Sample declares no data");
    }

    @Test
    @DisplayName("A reference to a schema the document lacks is refused, since an empty schema would accept anything")
    void anUnresolvedReferenceIsRefused() {
        ClosedEventSchemas schemas = sampleDocument(Map.of());

        assertThatThrownBy(() -> errorsOf(schemas, "{}"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("unresolved reference #/components/schemas/SampleData");
    }
}
