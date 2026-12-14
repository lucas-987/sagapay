package dev.treyer.sagapay.orchestrator.application.port.in;

import java.util.UUID;

/** No-op once the transfer has left {@code INITIATED}, so the eager path and the
 * resumption job can both call it. An unavailable ledger leaves the transfer {@code INITIATED},
 * for the resumption job to reserve later. */
public interface AdvanceTransferUseCase {

    void advanceTransfer(UUID transferId);
}
