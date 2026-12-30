package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

/** Thrown in the business transaction, which it fails: an event Kafka may refuse is never stored. */
class FraudResultPayloadTooLargeException extends RuntimeException {

    FraudResultPayloadTooLargeException(String eventType, int size, int limit) {
        super(eventType + " is " + size + " bytes long, over the limit of " + limit);
    }
}
