package dev.treyer.sagapay.gateway;

/** The fields of the gateway's log lines, which log searches depend on. */
public final class LogFields {

    public static final String CLIENT_ADDRESS = "client.address";
    public static final String CIRCUIT_BREAKER_NAME = "circuit_breaker.name";
    public static final String CIRCUIT_BREAKER_NEW_STATE = "circuit_breaker.state.to";
    public static final String CIRCUIT_BREAKER_PREVIOUS_STATE = "circuit_breaker.state.from";

    private LogFields() {}
}
