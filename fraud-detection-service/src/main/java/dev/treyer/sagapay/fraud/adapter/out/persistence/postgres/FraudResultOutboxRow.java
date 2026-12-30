package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A row of {@code outbox}, built only from the event it records: the payload column holds the bytes
 * published to Kafka, and the type column the type published with them. The traceparent column holds the trace current when the
 * event was written, which the relay continues when it publishes, and is null when there was none.
 */
final class FraudResultOutboxRow {

    private static final String TRANSFER_AGGREGATE = "Transfer";

    private final UUID id;
    private final String aggregateType;
    private final UUID aggregateId;
    private final String eventType;
    private final byte[] payload;
    private final @Nullable String traceparent;

    private FraudResultOutboxRow(
            UUID id,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            byte[] payload,
            @Nullable String traceparent) {
        this.id = Objects.requireNonNull(id, "id");
        this.aggregateType = Objects.requireNonNull(aggregateType, "aggregateType");
        this.aggregateId = Objects.requireNonNull(aggregateId, "aggregateId");
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.payload = Objects.requireNonNull(payload, "payload");
        this.traceparent = traceparent;
    }

    /** The id is the CloudEvent {@code id} of the publication, so a row republished after a crash keeps it. */
    static FraudResultOutboxRow fromOutgoingFraudResultEvent(
            OutgoingFraudResultEvent event, String eventType, byte[] payload, Optional<Traceparent> traceparent) {
        return new FraudResultOutboxRow(
                UUID.randomUUID(),
                TRANSFER_AGGREGATE,
                event.transferId(),
                eventType,
                payload,
                traceparent.map(Traceparent::header).orElse(null));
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

    byte[] getPayload() {
        return payload;
    }

    @Nullable
    String getTraceparent() {
        return traceparent;
    }
}
