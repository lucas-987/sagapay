package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * The limit of each client address. Proxies and exempt addresses are IP addresses or CIDR ranges;
 * a host name among them fails the start.
 */
@ConfigurationProperties(prefix = "gateway.address-limit")
record AddressRateLimitProperties(
        int requestsPerSecond,
        int burst,
        int maxTrackedAddresses,
        List<String> trustedProxies,
        List<String> exemptAddresses,
        long refusalLogIntervalMs) {

    // A higher rate leaves less than the clock's resolution between two requests.
    private static final long MAX_REQUESTS_PER_SECOND = Duration.ofSeconds(1).toNanos();

    AddressRateLimitProperties {
        if (requestsPerSecond <= 0 || requestsPerSecond > MAX_REQUESTS_PER_SECOND) {
            throw new IllegalArgumentException(
                    "gateway.address-limit.requests-per-second must be between 1 and " + MAX_REQUESTS_PER_SECOND);
        }
        requirePositive("gateway.address-limit.burst", burst);
        requirePositive("gateway.address-limit.max-tracked-addresses", maxTrackedAddresses);
        requirePositive("gateway.address-limit.refusal-log-interval-ms", refusalLogIntervalMs);
        trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
        exemptAddresses = exemptAddresses == null ? List.of() : List.copyOf(exemptAddresses);
    }

    private static void requirePositive(String property, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(property + " must be positive");
        }
    }
}
