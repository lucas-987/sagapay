package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** How the identity provider's key set is read. */
@ConfigurationProperties(prefix = "gateway.key-set")
record KeySetProperties(@DefaultValue("10000") long minReadIntervalMs) {

    KeySetProperties {
        if (minReadIntervalMs <= 0) {
            throw new IllegalArgumentException("gateway.key-set.min-read-interval-ms must be positive");
        }
    }
}
