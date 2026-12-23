package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What a user waits on each forwarded route group. A route reads a negative value as no timeout,
 * while its time limiter would fail every call and open the breaker.
 */
@ConfigurationProperties(prefix = "gateway")
record RouteTimeoutProperties(long ledgerTimeoutMs, long transfersTimeoutMs) {

    RouteTimeoutProperties {
        requirePositiveTimeout("gateway.ledger-timeout-ms", ledgerTimeoutMs);
        requirePositiveTimeout("gateway.transfers-timeout-ms", transfersTimeoutMs);
    }

    private static void requirePositiveTimeout(String property, long timeoutMs) {
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException(property + " must be positive: it bounds what a user waits");
        }
    }
}
