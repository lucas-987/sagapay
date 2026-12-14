package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import dev.treyer.sagapay.common.event.CloudEvent;
import dev.treyer.sagapay.common.event.TransferEventType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The envelope of {@code payments.transfers}, kept apart so that it is checked without a broker. */
final class TransferEvents {

    static final String SOURCE = "transfer-orchestrator";

    private TransferEvents() {}

    static CloudEvent<JsonNode> cloudEventFromPublishableEvent(PublishableEvent event, JsonMapper jsonMapper) {
        return CloudEvent.newInstance(
                event.id(),
                SOURCE,
                TransferEventType.cloudEventType(event.eventType()),
                event.aggregateId().toString(),
                jsonMapper.readTree(event.payload()));
    }
}
