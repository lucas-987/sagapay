package dev.treyer.sagapay.fraud.adapter.in.kafka;

import java.math.BigDecimal;
import java.util.UUID;

/** The part of a transfer CloudEvent that fraud reads; every other field is ignored. */
public record TransferEventMessage(UUID id, Payload data) {

    public record Payload(
            String eventType, UUID transferId, UUID senderId, UUID recipientId, BigDecimal amount, String currency) {}
}
