package dev.treyer.sagapay.fraud.adapter.out.outbox;

import java.util.UUID;

/**
 * An outbox row still to publish, as the relay reads it: {@code payload} is the stored JSON, and the
 * aggregate is the key.
 */
record PublishableEvent(UUID id, UUID aggregateId, String eventType, String payload) {}
