package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The limits of each user: one for the requests that send money, one for all the others. The timeout
 * is what a request waits for Redis at most before it is accepted uncounted.
 */
@ConfigurationProperties(prefix = "gateway.user-limit")
record UserRateLimitProperties(Limit moneySending, Limit otherRequests, Duration timeout) {

    record Limit(int requestsPerSecond, int burst) {}

    UserRateLimitProperties {
        requireCounted("gateway.user-limit.money-sending", moneySending);
        requireCounted("gateway.user-limit.other-requests", otherRequests);
        if (!timeout.isPositive()) {
            throw new IllegalArgumentException("gateway.user-limit.timeout must be positive");
        }
    }

    private static void requireCounted(String property, Limit limit) {
        if (limit.requestsPerSecond() <= 0) {
            throw new IllegalArgumentException(property + ".requests-per-second must be positive");
        }
        // The rate limiter keeps its counters for twice the time of a full refill, in whole seconds,
        // and stores none when that rounds down to zero: the limit would never apply.
        if (2L * limit.burst() < limit.requestsPerSecond()) {
            throw new IllegalArgumentException(property + ".burst must be at least half of requests-per-second");
        }
    }
}
