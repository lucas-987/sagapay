package dev.treyer.sagapay.orchestrator.config;

import java.net.URI;

/**
 * How the orchestrator asks for its own token for the ledger. The credential is its certificate,
 * held by the SSL bundle named here. The client id has no default: a missing or blank value must
 * stop the start, not leave the saga without a token.
 */
public record LedgerAuthProperties(
        String clientId, URI tokenUri, long refreshSkewMs, long requestTimeoutMs, String sslBundle) {

    public LedgerAuthProperties {
        require(clientId != null && !clientId.isBlank(), "ledger.auth.client-id must not be blank");
        require(sslBundle != null && !sslBundle.isBlank(), "ledger.auth.ssl-bundle must not be blank");
        require(tokenUri != null, "ledger.auth.token-uri must be set");
        require(refreshSkewMs > 0, "ledger.auth.refresh-skew-ms must be positive");
        require(requestTimeoutMs > 0, "ledger.auth.request-timeout-ms must be positive");
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }
}
