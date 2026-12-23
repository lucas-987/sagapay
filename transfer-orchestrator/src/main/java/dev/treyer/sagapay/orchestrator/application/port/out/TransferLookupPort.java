package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferLookupPort {

    Optional<Transfer> find(UUID id);

    /** Newest first, strictly after {@code (afterCreatedAt, afterId)} when given. */
    List<Transfer> listPageForUser(
            UUID userId,
            boolean includeSent,
            boolean includeReceived,
            TransferStatus status,
            Instant afterCreatedAt,
            UUID afterId,
            int maxRows);
}
