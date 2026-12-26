package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

/** The orchestrator's own token for the ledger, whether or not a user is behind the call. */
public interface LedgerTokenProvider {

    /** A token valid for at least a short while longer. */
    String token();

    /** Forgets the token the ledger refused, so that the next call asks for a new one. */
    void drop();

    /**
     * The orchestrator's certificate was renewed: forgets the token bound to the previous one, and
     * asks for the next one with the renewed certificate.
     */
    default void renewCertificate() {}
}
