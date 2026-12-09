package dev.treyer.sagapay.orchestrator.application.port.out;

/** Records an event to publish, in the transaction of the change it reports. */
public interface OutboxPort {

    void save(OutgoingTransferEvent event);
}
