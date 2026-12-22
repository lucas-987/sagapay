package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.Transfer;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

public interface TransferInitiationPort {

    /** @return false when a transfer with this sender and idempotency key already exists. */
    boolean tryInitiate(
            UUID id,
            UUID idempotencyKey,
            UUID senderId,
            UUID senderAccountId,
            UUID recipientId,
            UUID recipientAccountId,
            BigDecimal amount,
            String currency,
            String note);

    Optional<Transfer> lookupByIdempotencyKey(UUID senderId, UUID idempotencyKey);
}
