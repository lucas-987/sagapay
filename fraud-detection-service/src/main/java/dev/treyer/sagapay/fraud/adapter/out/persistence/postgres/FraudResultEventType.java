package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

/** The names the event contract gives the events of {@code payments.fraud.results}, as stored. */
enum FraudResultEventType {
    TRANSFER_CLEARED("TransferCleared"),
    TRANSFER_FLAGGED("TransferFlagged");

    private final String wireName;

    FraudResultEventType(String wireName) {
        this.wireName = wireName;
    }

    /** The name on the wire, which is part of the event contract. */
    String wireName() {
        return wireName;
    }
}
