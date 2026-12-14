package dev.treyer.sagapay.orchestrator.application.port.in;

/** Ends the transfers whose screening deadline or confirmation window has passed,
 * and releases their reservation. */
public interface ExpireOverdueTransfersUseCase {

    /** @return how many transfers were failed before the run ended (it stops
     * early if the ledger is unavailable). */
    int expireOverdueTransfers();
}
