package dev.treyer.sagapay.fraud.application;

/** The business fields of the fraud detection service's log lines, which log searches depend on. */
public final class LogFields {

    public static final String DELETED_OUTBOX_ROW_COUNT = "outbox.deleted.count";
    public static final String FRAUD_DECISION = "fraud.decision";
    public static final String FRAUD_SCORE = "fraud.score";
    public static final String SENDER_ID = "sender.id";
    public static final String TRANSFER_ID = "transfer.id";

    private LogFields() {}
}
