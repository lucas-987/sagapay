package dev.treyer.sagapay.orchestrator.contract;

import com.networknt.schema.Error;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class ClosedEventSchemasTest {

    private static final ClosedEventSchemas SCHEMAS = ClosedEventSchemas.load();

    private static final String COMMON_FIELDS = "\"transferId\":\"0a1b2c3d-0000-4000-8000-000000000001\","
            + "\"senderId\":\"0a1b2c3d-0000-4000-8000-000000000003\","
            + "\"recipientId\":\"0a1b2c3d-0000-4000-8000-000000000005\","
            + "\"amount\":\"25.0000\",\"currency\":\"EUR\"";

    private static List<Error> errorsOf(String messageName, String data) {
        return SCHEMAS.validateData(messageName, data);
    }

    @Test
    @DisplayName("A blocked transfer with every field of its contract and its deadline passes")
    void aPayloadAsTheContractDeclaresItPasses() {
        assertThat(
                        errorsOf(
                                "TransferBlocked",
                                "{" + COMMON_FIELDS
                                        + ",\"eventType\":\"TransferBlocked\",\"confirmationDeadline\":\"2026-12-01T10:02:00Z\"}"))
                .isEmpty();
    }

    @Test
    @DisplayName("A field the contract does not declare fails, though the contract leaves its objects open")
    void anAddedFieldFails() {
        assertThat(errorsOf(
                        "TransferPosted", "{" + COMMON_FIELDS + ",\"eventType\":\"TransferPosted\",\"note\":\"rent\"}"))
                .extracting(
                        Error::getKeyword,
                        Error::getProperty,
                        error -> error.getInstanceLocation().toString())
                .containsExactly(tuple("additionalProperties", "note", ""));
    }

    @Test
    @DisplayName("A required field left out fails")
    void aDroppedFieldFails() {
        assertThat(errorsOf(
                        "TransferInitiated",
                        "{\"transferId\":\"0a1b2c3d-0000-4000-8000-000000000001\","
                                + "\"senderId\":\"0a1b2c3d-0000-4000-8000-000000000003\","
                                + "\"recipientId\":\"0a1b2c3d-0000-4000-8000-000000000005\","
                                + "\"amount\":\"25.0000\",\"eventType\":\"TransferInitiated\"}"))
                .extracting(
                        Error::getKeyword,
                        Error::getProperty,
                        error -> error.getInstanceLocation().toString())
                .containsExactly(tuple("required", "currency", ""));
    }

    @Test
    @DisplayName("A renamed field fails twice: the new name is undeclared and the contract's name is missing")
    void aRenamedFieldFails() {
        assertThat(errorsOf(
                        "TransferFailed",
                        "{" + COMMON_FIELDS + ",\"eventType\":\"TransferFailed\",\"cause\":\"INSUFFICIENT_FUNDS\"}"))
                .extracting(
                        Error::getKeyword,
                        Error::getProperty,
                        error -> error.getInstanceLocation().toString())
                .containsExactlyInAnyOrder(tuple("required", "reason", ""), tuple("additionalProperties", "cause", ""));
    }

    @Test
    @DisplayName("The field a message adds to the common payload is required on that message")
    void theFieldOfAnAllOfPartStaysRequired() {
        assertThat(errorsOf("TransferBlocked", "{" + COMMON_FIELDS + ",\"eventType\":\"TransferBlocked\"}"))
                .extracting(
                        Error::getKeyword,
                        Error::getProperty,
                        error -> error.getInstanceLocation().toString())
                .containsExactly(tuple("required", "confirmationDeadline", ""));
    }

    @Test
    @DisplayName("A field whose value is not in the form its contract declares fails")
    void aFieldInTheWrongFormFails() {
        assertThat(errorsOf(
                        "TransferBlocked",
                        "{" + COMMON_FIELDS
                                + ",\"eventType\":\"TransferBlocked\",\"confirmationDeadline\":\"1764583320000\"}"))
                .extracting(
                        Error::getKeyword,
                        Error::getProperty,
                        error -> error.getInstanceLocation().toString())
                .containsExactly(tuple("format", null, "/confirmationDeadline"));
    }

    @Test
    @DisplayName("A reason outside the contract's list fails")
    void aReasonOutsideTheContractFails() {
        assertThat(errorsOf(
                        "TransferFailed",
                        "{" + COMMON_FIELDS + ",\"eventType\":\"TransferFailed\",\"reason\":\"LEDGER_DOWN\"}"))
                .extracting(
                        Error::getKeyword,
                        Error::getProperty,
                        error -> error.getInstanceLocation().toString())
                .containsExactly(tuple("enum", null, "/reason"));
    }

    @Test
    @DisplayName("A message the contract does not declare is refused")
    void anUnknownMessageIsRefused() {
        assertThatThrownBy(() -> errorsOf("TransferRefunded", "{}"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no message TransferRefunded in asyncapi/events.asyncapi.yaml");
    }
}
