package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import java.util.UUID;

/**
 * An outbox row still to publish, as the relay reads it: {@code payload} is the stored JSON, and
 * {@code traceparent} the trace the row was written in, null when it was written in none.
 */
record PublishableEvent(
        UUID id, UUID aggregateId, String partitionKey, String eventType, String payload, String traceparent) {}
