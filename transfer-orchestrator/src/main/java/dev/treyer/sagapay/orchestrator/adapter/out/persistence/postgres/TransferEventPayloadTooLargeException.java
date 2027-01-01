package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

/** Thrown in the business transaction, which it fails: an event Kafka may refuse is never stored. */
class TransferEventPayloadTooLargeException extends RuntimeException {

    TransferEventPayloadTooLargeException(String eventType, int size, int limit) {
        super(eventType + " is " + size + " bytes long, over the limit of " + limit);
    }
}
