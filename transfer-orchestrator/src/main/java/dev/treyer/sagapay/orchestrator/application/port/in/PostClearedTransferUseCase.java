package dev.treyer.sagapay.orchestrator.application.port.in;

import java.util.UUID;

/** No-op once the transfer has left {@code CLEARED}. An unavailable ledger leaves the transfer
 * {@code CLEARED}, or {@code FAILED} with its release pending, for the resumption job to finish. */
public interface PostClearedTransferUseCase {

    void postClearedTransfer(UUID transferId);
}
