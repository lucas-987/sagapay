package dev.treyer.sagapay.orchestrator.application.port.out;

/** Records an event to publish, in the transaction of the change it reports. */
public interface OutgoingTransferEventPublishingPort {

    void enqueue(OutgoingTransferEvent event);
}
