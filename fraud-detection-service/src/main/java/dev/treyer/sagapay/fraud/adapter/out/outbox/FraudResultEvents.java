package dev.treyer.sagapay.fraud.adapter.out.outbox;

import dev.treyer.sagapay.common.event.CloudEvent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class FraudResultEvents {

    static final String SOURCE = "fraud-detection-service";

    /** The version of the event contract, appended to the stored name to make the CloudEvent type. */
    private static final String CONTRACT_VERSION = ".v1";

    private FraudResultEvents() {}

    static CloudEvent<JsonNode> cloudEventFromPublishableEvent(PublishableEvent event, JsonMapper jsonMapper) {
        return CloudEvent.newInstance(
                event.id(),
                SOURCE,
                event.eventType() + CONTRACT_VERSION,
                event.aggregateId().toString(),
                jsonMapper.readTree(event.payload()));
    }
}
