package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import java.time.Instant;
import java.util.UUID;

/** The part of a {@code payments.transfers} CloudEvent the stream reads; the rest is ignored. */
record TransferEventMessage(UUID id, String type, Payload data) {

    record Payload(
            UUID transferId,
            UUID senderId,
            UUID recipientId,
            String amount,
            String currency,
            String reason,
            Instant confirmationDeadline) {}
}
