package dev.treyer.sagapay.orchestrator.application;

/** The fields of the orchestrator service's log lines, which log searches depend on. */
public final class LogFields {

    public static final String CIRCUIT_BREAKER_NAME = "circuit_breaker.name";
    public static final String CIRCUIT_BREAKER_NEW_STATE = "circuit_breaker.state.to";
    public static final String CIRCUIT_BREAKER_PREVIOUS_STATE = "circuit_breaker.state.from";
    public static final String DELETED_OUTBOX_ROW_COUNT = "outbox.deleted.count";
    public static final String FAILED_TRANSFER_COUNT = "transfer.failed.count";
    public static final String RPC_STATUS_CODE = "rpc.response.status_code";
    public static final String IDEMPOTENCY_KEY = "idempotency.key";
    public static final String KAFKA_OFFSET = "messaging.kafka.offset";
    public static final String KAFKA_PARTITION = "messaging.destination.partition.id";
    public static final String KAFKA_TOPIC = "messaging.destination.name";
    public static final String LEDGER_REFUSAL_STATUS = "ledger.status";
    public static final String REASON = "reason";
    public static final String RESUMED_TRANSFER_COUNT = "transfer.resumed.count";
    public static final String SENDER_ID = "sender.id";
    public static final String TOKEN_FAILURE_MESSAGE = "failure";
    public static final String TRANSFER_FAILURE_REASON = "transfer.failure_reason";
    public static final String TRANSFER_ID = "transfer.id";
    public static final String USER_ID = "user.id";

    private LogFields() {}
}
