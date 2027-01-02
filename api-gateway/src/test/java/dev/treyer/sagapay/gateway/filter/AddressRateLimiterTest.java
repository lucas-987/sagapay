package dev.treyer.sagapay.gateway.filter;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AddressRateLimiterTest {

    private static final InetAddress FIRST = InetAddress.ofLiteral("203.0.113.1");
    private static final InetAddress SECOND = InetAddress.ofLiteral("203.0.113.2");
    private static final InetAddress THIRD = InetAddress.ofLiteral("203.0.113.3");

    // Starts below zero and close to nothing, as System.nanoTime() may.
    private final AtomicLong nanoTime = new AtomicLong(-5_000_000_000L);

    private AddressRateLimiter limiter(int requestsPerSecond, int burst, int maxTrackedAddresses, String... exempt) {
        return new AddressRateLimiter(requestsPerSecond, burst, maxTrackedAddresses, List.of(exempt), nanoTime::get);
    }

    private void advance(Duration duration) {
        nanoTime.addAndGet(duration.toNanos());
    }

    private static List<Duration> admit(AddressRateLimiter limiter, InetAddress address, int requests) {
        return IntStream.range(0, requests)
                .mapToObj(request -> limiter.tryAdmit(address).retryDelay())
                .toList();
    }

    @Test
    void anInactiveAddressSendsAFullBurstAtOnceAndTheNextRequestIsRefused() {
        AddressRateLimiter limiter = limiter(10, 3, 100);

        assertThat(admit(limiter, FIRST, 4))
                .containsExactly(Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ofMillis(100));
    }

    @Test
    void afterTheBurstOnlyTheSustainedRateIsAdmitted() {
        AddressRateLimiter limiter = limiter(10, 3, 100);
        admit(limiter, FIRST, 3);

        advance(Duration.ofMillis(100).minusNanos(1));
        assertThat(limiter.tryAdmit(FIRST).retryDelay()).isEqualTo(Duration.ofNanos(1));
        advance(Duration.ofNanos(1));
        assertThat(admit(limiter, FIRST, 2)).containsExactly(Duration.ZERO, Duration.ofMillis(100));
    }

    @Test
    void aRefusedRequestCostsNothing() {
        AddressRateLimiter limiter = limiter(10, 1, 100);
        admit(limiter, FIRST, 50);

        advance(Duration.ofMillis(100));

        assertThat(limiter.tryAdmit(FIRST).retryDelay()).isEqualTo(Duration.ZERO);
    }

    @Test
    void aLongPauseGivesBackOneBurstAndNoMore() {
        AddressRateLimiter limiter = limiter(10, 2, 100);
        admit(limiter, FIRST, 2);

        advance(Duration.ofHours(1));

        assertThat(admit(limiter, FIRST, 3)).containsExactly(Duration.ZERO, Duration.ZERO, Duration.ofMillis(100));
    }

    @Test
    void eachAddressHasItsOwnAllowance() {
        AddressRateLimiter limiter = limiter(10, 1, 100);
        admit(limiter, FIRST, 2);

        assertThat(limiter.tryAdmit(SECOND).retryDelay()).isEqualTo(Duration.ZERO);
    }

    @Test
    void anExemptAddressOrRangeIsNeverRefusedNorTracked() {
        AddressRateLimiter limiter = limiter(10, 1, 100, "203.0.113.1", "10.0.0.0/8", "2001:db8::/32");

        for (String exempt : List.of("203.0.113.1", "10.200.0.7", "2001:db8::9")) {
            assertThat(admit(limiter, InetAddress.ofLiteral(exempt), 3))
                    .containsExactly(Duration.ZERO, Duration.ZERO, Duration.ZERO);
        }
        assertThat(limiter.countTrackedAddresses()).isZero();
        assertThat(admit(limiter, SECOND, 2)).containsExactly(Duration.ZERO, Duration.ofMillis(100));
    }

    @Test
    void anExemptAddressNamedByAHostNameIsRefused() {
        assertThatThrownBy(() -> limiter(10, 1, 100, "load.example.org"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ipAddress load.example.org doesn't look like an IP Address. Is it a host name?");
    }

    @Test
    void requestsOfOneAddressArrivingTogetherAreAdmittedUpToTheBurstOnly() throws Exception {
        int threads = 8;
        int requestsPerThread = 5_000;
        AddressRateLimiter limiter = limiter(10, requestsPerThread, 100);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Long> sender = () -> {
            start.await();
            return admit(limiter, FIRST, requestsPerThread).stream()
                    .filter(Duration::isZero)
                    .count();
        };

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<Long>> admitted = IntStream.range(0, threads)
                    .mapToObj(thread -> executor.submit(sender))
                    .toList();
            start.countDown();

            long total = 0;
            for (Future<Long> ofOneThread : admitted) {
                total += ofOneThread.get(30, TimeUnit.SECONDS);
            }
            assertThat(total).isEqualTo(requestsPerThread);
        }
    }

    @Test
    void theNumberOfTrackedAddressesStaysWithinItsBound() {
        AddressRateLimiter limiter = limiter(10, 1, 100);

        for (int host = 0; host < 1000; host++) {
            limiter.tryAdmit(InetAddress.ofLiteral("10.0." + host / 250 + "." + host % 250));
        }

        assertThat(limiter.countTrackedAddresses()).isEqualTo(100);
    }

    @Test
    void theAddressSeenLeastRecentlyIsForgottenFirst() {
        AddressRateLimiter limiter = limiter(10, 1, 2);
        limiter.tryAdmit(FIRST);
        limiter.tryAdmit(SECOND);
        // Refused, but seen: the second address is now the least recent.
        limiter.tryAdmit(FIRST);

        limiter.tryAdmit(THIRD);

        assertThat(limiter.tryAdmit(FIRST).retryDelay()).isEqualTo(Duration.ofMillis(100));
        assertThat(limiter.tryAdmit(SECOND).retryDelay()).isEqualTo(Duration.ZERO);
    }
}
