package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A row of {@code outbox}, built only from the event it records: the payload column holds that
 * event's payload record and nothing else. The headers column holds the trace current when the event
 * was written, which the relay continues when it publishes.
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

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "headers", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String headers;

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
            String headers,
            Instant createdAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.aggregateType = Objects.requireNonNull(aggregateType, "aggregateType");
        this.aggregateId = Objects.requireNonNull(aggregateId, "aggregateId");
        this.partitionKey = Objects.requireNonNull(partitionKey, "partitionKey");
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.payload = Objects.requireNonNull(payload, "payload");
        this.headers = Objects.requireNonNull(headers, "headers");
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
                jsonMapper.writeValueAsString(traceparent
                        .map(current -> Map.of(Traceparent.HEADER_NAME, current.header()))
                        .orElse(Map.of())),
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

    String getHeaders() {
        return headers;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
