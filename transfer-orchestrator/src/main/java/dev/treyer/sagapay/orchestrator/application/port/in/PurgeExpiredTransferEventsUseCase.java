package dev.treyer.sagapay.orchestrator.application.port.in;

/** Deletes the transfer events kept longer than their retention period. */
public interface PurgeExpiredTransferEventsUseCase {

    /** @return how many events one batch deleted */
    int purgeExpiredTransferEvents();
}
