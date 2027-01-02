package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** How the identity provider's key set is read. */
@ConfigurationProperties(prefix = "gateway.key-set")
record KeySetProperties(long minReadIntervalMs, long readTimeoutMs) {

    KeySetProperties {
        if (minReadIntervalMs <= 0) {
            throw new IllegalArgumentException("gateway.key-set.min-read-interval-ms must be positive");
        }
        if (readTimeoutMs <= 0) {
            throw new IllegalArgumentException("gateway.key-set.read-timeout-ms must be positive");
        }
    }
}
