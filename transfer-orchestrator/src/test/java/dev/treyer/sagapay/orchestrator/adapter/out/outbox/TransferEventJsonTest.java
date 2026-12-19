package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@JsonTest
class TransferEventJsonTest {

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void aRowIsPublishedWithTheEnvelopeOfItsStoredFields() {
        UUID rowId = UUID.fromString("0b1a7c52-7d5e-4a39-9f0e-2f6c1d8e4a10");
        String transfer = "6f0c6a1e-3b7a-4a88-8c11-5d9a1e0b7c22";
        String sender = "a3e9b6d4-1c2f-4e7a-b5d8-90c1f2e3a4b5";
        String payload = "{\"transferId\":\"%s\",\"senderId\":\"%s\"}".formatted(transfer, sender);

        String json = jsonMapper.writeValueAsString(TransferEvents.cloudEventFromPublishableEvent(
                new PublishableEvent(rowId, UUID.fromString(transfer), sender, "FundsReserved", payload, null),
                jsonMapper));

        ObjectNode event = (ObjectNode) jsonMapper.readTree(json);
        assertThat(Instant.parse(event.remove("time").asString())).isNotNull();
        assertThat(event).isEqualTo(jsonMapper.readTree("""
                        {"id":"0b1a7c52-7d5e-4a39-9f0e-2f6c1d8e4a10","source":"transfer-orchestrator",\
                        "type":"FundsReserved.v1","subject":"%s","traceparent":null,\
                        "data":{"transferId":"%s","senderId":"%s"}}""".formatted(transfer, transfer, sender)));
    }
}
