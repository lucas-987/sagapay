package dev.treyer.sagapay.orchestrator.application.port.in;

import java.util.UUID;

/** No-op once the transfer has left {@code INITIATED}, so the eager path and the
 * reprise poller can both call it. An unavailable ledger leaves the transfer {@code INITIATED},
 * for the reprise poller to reserve later. */
public interface AdvanceSagaUseCase {

    void advance(UUID transferId);
}
