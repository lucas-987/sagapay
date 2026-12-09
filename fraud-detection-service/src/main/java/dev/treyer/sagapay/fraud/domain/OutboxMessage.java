package dev.treyer.sagapay.fraud.domain;

import java.util.UUID;

/** {@code payload} is the JSON stored in the outbox row. */
public record OutboxMessage(UUID id, String aggregateType, UUID aggregateId, String eventType, String payload) {}
