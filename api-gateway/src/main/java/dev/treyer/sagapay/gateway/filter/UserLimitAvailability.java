package dev.treyer.sagapay.gateway.filter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells an operator when requests pass without being counted: a counter of those requests, and one
 * line, with its cause, when Redis stops answering and one when it answers again.
 */
@Component
public final class UserLimitAvailability {

    private static final Logger log = LoggerFactory.getLogger(UserLimitAvailability.class);
    private static final String UNCOUNTED_REQUESTS_METER = "ratelimit.check.skipped";

    private final Counter uncountedRequests;
    private final AtomicBoolean isUnavailable = new AtomicBoolean();

    public UserLimitAvailability(MeterRegistry meterRegistry) {
        // Registered from the start, so that an alert on its increase sees the first request.
        this.uncountedRequests = meterRegistry.counter(UNCOUNTED_REQUESTS_METER);
    }

    void recordRequest(boolean isCounted, @Nullable Throwable failure) {
        if (!isCounted) {
            uncountedRequests.increment();
        }
        if (isUnavailable.compareAndSet(isCounted, !isCounted)) {
            if (isCounted) {
                log.info("redis available again, the per-user limit applies");
            } else {
                log.atWarn().setCause(failure).log("redis unavailable, requests are accepted without a per-user limit");
            }
        }
    }
}
