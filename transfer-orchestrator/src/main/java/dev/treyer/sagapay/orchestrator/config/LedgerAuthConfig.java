package dev.treyer.sagapay.orchestrator.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;

/** Read with {@code @Value}: configuration properties binding leaves an unresolved placeholder in
 * the value instead of failing, which would start the service with the placeholder as client id. */
@Configuration
class LedgerAuthConfig {

    @Bean
    LedgerAuthProperties ledgerAuthProperties(
            @Value("${ledger.auth.client-id}") String clientId,
            @Value("${ledger.auth.token-uri}") URI tokenUri,
            @Value("${ledger.auth.refresh-skew-ms}") long refreshSkewMs,
            @Value("${ledger.auth.request-timeout-ms}") long requestTimeoutMs,
            @Value("${ledger.auth.ssl-bundle}") String sslBundle) {
        // The certificate is the only credential, and only a TLS connection presents it. Checked here
        // rather than in the record, which HTTP-level tests give a plain endpoint.
        if (!"https".equalsIgnoreCase(tokenUri.getScheme())) {
            throw new IllegalArgumentException("ledger.auth.token-uri must be an https address");
        }
        return new LedgerAuthProperties(clientId, tokenUri, refreshSkewMs, requestTimeoutMs, sslBundle);
    }
}
