package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A row of {@code outbox}, built only from the event it records: the payload column holds that
 * event's payload record and nothing else. The traceparent column holds the trace current when the
 * event was written, which the relay continues when it publishes, and is null when there was none.
 */
@Entity
@Table(name = "outbox")
class TransferEventOutboxRow {

    private static final String TRANSFER_AGGREGATE = "Transfer";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "aggregate_type", nullable = false, updatable = false, length = 32)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false, updatable = false)
    private UUID aggregateId;

    @Column(name = "partition_key", nullable = false, updatable = false)
    private String partitionKey;

    @Column(name = "event_type", nullable = false, updatable = false, length = 32)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "traceparent", updatable = false, length = 55)
    private @Nullable String traceparent;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TransferEventOutboxRow() {}

    private TransferEventOutboxRow(
            UUID id,
            String aggregateType,
            UUID aggregateId,
            String partitionKey,
            String eventType,
            String payload,
            @Nullable String traceparent,
            Instant createdAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.aggregateType = Objects.requireNonNull(aggregateType, "aggregateType");
        this.aggregateId = Objects.requireNonNull(aggregateId, "aggregateId");
        this.partitionKey = Objects.requireNonNull(partitionKey, "partitionKey");
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.payload = Objects.requireNonNull(payload, "payload");
        this.traceparent = traceparent;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    /** The id is the CloudEvent {@code id} of the publication, so a row republished after a crash keeps it. */
    static TransferEventOutboxRow fromOutgoingTransferEvent(
            OutgoingTransferEvent event, JsonMapper jsonMapper, Optional<Traceparent> traceparent) {
        TransferEventPayload payload = TransferEventPayload.fromOutgoingTransferEvent(event);
        return new TransferEventOutboxRow(
                UUID.randomUUID(),
                TRANSFER_AGGREGATE,
                event.transfer().getId(),
                payload.senderId().toString(),
                payload.eventType(),
                jsonMapper.writeValueAsString(payload),
                traceparent.map(Traceparent::header).orElse(null),
                event.occurredAt());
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

    String getPartitionKey() {
        return partitionKey;
    }

    String getEventType() {
        return eventType;
    }

    String getPayload() {
        return payload;
    }

    @Nullable
    String getTraceparent() {
        return traceparent;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
