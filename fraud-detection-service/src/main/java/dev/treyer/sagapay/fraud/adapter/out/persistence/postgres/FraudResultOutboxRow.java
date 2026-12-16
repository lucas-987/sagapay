package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;
import java.util.UUID;

/**
 * A row of {@code outbox}, built only from the event it records: the payload column holds that
 * event's payload record and nothing else.
 */
final class FraudResultOutboxRow {

    private static final String TRANSFER_AGGREGATE = "Transfer";

    private final UUID id;
    private final String aggregateType;
    private final UUID aggregateId;
    private final String eventType;
    private final String payload;

    private FraudResultOutboxRow(UUID id, String aggregateType, UUID aggregateId, String eventType, String payload) {
        this.id = Objects.requireNonNull(id, "id");
        this.aggregateType = Objects.requireNonNull(aggregateType, "aggregateType");
        this.aggregateId = Objects.requireNonNull(aggregateId, "aggregateId");
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.payload = Objects.requireNonNull(payload, "payload");
    }

    /** The id is the CloudEvent {@code id} of the publication, so a row republished after a crash keeps it. */
    static FraudResultOutboxRow fromOutgoingFraudResultEvent(OutgoingFraudResultEvent event, JsonMapper jsonMapper) {
        FraudResultPayload payload = FraudResultPayload.fromOutgoingFraudResultEvent(event);
        return new FraudResultOutboxRow(
                UUID.randomUUID(),
                TRANSFER_AGGREGATE,
                event.transferId(),
                payload.eventType().wireName(),
                jsonMapper.writeValueAsString(payload));
    }

    UUID getId() {
        return id;
    }

    String getAggregateType() {
        return aggregateType;
    }

    UUID getAggregateId() {
        return aggregateId;
    }

    String getEventType() {
        return eventType;
    }

    String getPayload() {
        return payload;
    }
}
