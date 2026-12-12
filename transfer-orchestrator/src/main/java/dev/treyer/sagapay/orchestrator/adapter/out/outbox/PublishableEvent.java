package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import java.util.UUID;

/** An outbox row still to publish, as the relay reads it: {@code payload} is the stored JSON. */
record PublishableEvent(UUID id, UUID aggregateId, String partitionKey, String eventType, String payload) {}
