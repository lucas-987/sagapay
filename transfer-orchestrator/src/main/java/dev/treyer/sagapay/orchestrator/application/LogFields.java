package dev.treyer.sagapay.orchestrator.application;

/** The business fields of the orchestrator service's log lines, which log searches depend on. */
public final class LogFields {

    public static final String FAILED_TRANSFER_COUNT = "transfer.failed.count";
    public static final String IDEMPOTENCY_KEY = "idempotency.key";
    public static final String LEDGER_REFUSAL_STATUS = "ledger.status";
    public static final String RESUMED_TRANSFER_COUNT = "transfer.resumed.count";
    public static final String SENDER_ID = "sender.id";
    public static final String TRANSFER_FAILURE_REASON = "transfer.failure_reason";
    public static final String TRANSFER_ID = "transfer.id";
    public static final String USER_ID = "user.id";

    private LogFields() {}
}
