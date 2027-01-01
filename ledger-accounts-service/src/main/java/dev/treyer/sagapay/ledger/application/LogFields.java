package dev.treyer.sagapay.ledger.application;

/** The fields of the ledger service's log lines, which log searches depend on. */
public final class LogFields {

    public static final String ACCOUNT_HANDLE = "account.handle";
    public static final String ACCOUNT_ID = "account.id";
    public static final String EXPIRED_RESERVATION_COUNT = "reservation.expired.count";
    public static final String POSTING_ENTRY_GROUP = "posting.entry_group";
    public static final String RESERVATION_EXPIRES_AT = "reservation.expires_at";
    public static final String RESERVATION_ID = "reservation.id";
    public static final String RPC_METHOD = "rpc.method";
    public static final String RPC_STATUS_CODE = "rpc.response.status_code";
    public static final String SEEDED_ACCOUNT_COUNT = "seed.accounts.count";
    public static final String SEED_MANIFEST_PATH = "seed.manifest.path";
    public static final String TRANSFER_ID = "transfer.id";

    private LogFields() {}
}
