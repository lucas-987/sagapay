package dev.treyer.sagapay.gateway.filter;

import org.springframework.security.util.matcher.InetAddressMatcher;
import org.springframework.security.util.matcher.InetAddressMatchers;

import java.net.InetAddress;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * A token bucket per address, held in the memory of this instance. Each bucket is stored as one
 * instant, the one at which it is full again (the generic cell rate algorithm).
 */
public final class AddressRateLimiter {

    private static final float LOAD_FACTOR = 0.75f;

    private final long requestIntervalNanos;
    private final long burstToleranceNanos;
    private final List<InetAddressMatcher> exemptAddresses;
    private final LongSupplier nanoTime;
    // Past: a full bucket. Further ahead than the burst allows: an empty one.
    private final Map<InetAddress, Long> bucketFullAtNanosByAddress;

    public AddressRateLimiter(
            int requestsPerSecond,
            int burst,
            int maxTrackedAddresses,
            List<String> exemptAddresses,
            LongSupplier nanoTime) {
        this.requestIntervalNanos = Duration.ofSeconds(1).toNanos() / requestsPerSecond;
        this.burstToleranceNanos = (burst - 1) * requestIntervalNanos;
        this.exemptAddresses =
                exemptAddresses.stream().map(InetAddressMatchers::fromIpAddress).toList();
        this.nanoTime = nanoTime;
        // Access order: an address that keeps sending, refused or not, is the last to be forgotten.
        this.bucketFullAtNanosByAddress = new LinkedHashMap<>(16, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<InetAddress, Long> eldest) {
                return size() > maxTrackedAddresses;
            }
        };
    }

    Admission tryAdmit(InetAddress address) {
        if (isExempt(address)) {
            return Admission.ADMITTED;
        }
        synchronized (bucketFullAtNanosByAddress) {
            long now = nanoTime.getAsLong();
            Long stored = bucketFullAtNanosByAddress.get(address);
            // Differences, not comparisons: System.nanoTime() may be negative or wrap around.
            long bucketFullAt = stored != null && stored - now > 0 ? stored : now;
            long delayNanos = bucketFullAt - now - burstToleranceNanos;
            if (delayNanos > 0) {
                return new Admission(Duration.ofNanos(delayNanos));
            }
            bucketFullAtNanosByAddress.put(address, bucketFullAt + requestIntervalNanos);
            return Admission.ADMITTED;
        }
    }

    int countTrackedAddresses() {
        synchronized (bucketFullAtNanosByAddress) {
            return bucketFullAtNanosByAddress.size();
        }
    }

    private boolean isExempt(InetAddress address) {
        return exemptAddresses.stream().anyMatch(exempt -> exempt.matches(address));
    }

    /** The outcome of a request: admitted with no delay, or refused until the delay has passed. */
    record Admission(Duration retryDelay) {

        private static final Admission ADMITTED = new Admission(Duration.ZERO);

        boolean isAdmitted() {
            return retryDelay.isZero();
        }
    }
}
