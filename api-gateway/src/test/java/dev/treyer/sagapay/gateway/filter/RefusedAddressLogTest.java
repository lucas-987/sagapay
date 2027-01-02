package dev.treyer.sagapay.gateway.filter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RefusedAddressLogTest {

    private static final InetAddress FIRST = InetAddress.ofLiteral("203.0.113.1");
    private static final InetAddress SECOND = InetAddress.ofLiteral("203.0.113.2");
    private static final InetAddress THIRD = InetAddress.ofLiteral("2001:db8::3");

    private final Logger logger = (Logger) LoggerFactory.getLogger(RefusedAddressLog.class);
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();
    // Starts below zero and close to nothing, as System.nanoTime() may.
    private final AtomicLong nanoTime = new AtomicLong(-5_000_000_000L);

    @BeforeEach
    void capture() {
        lines.start();
        logger.addAppender(lines);
    }

    @AfterEach
    void release() {
        logger.detachAppender(lines);
    }

    private RefusedAddressLog refusedAddressLog(int maxAddresses) {
        return new RefusedAddressLog(Duration.ofSeconds(60), maxAddresses, nanoTime::get);
    }

    private void advance(Duration duration) {
        nanoTime.addAndGet(duration.toNanos());
    }

    private record Line(Level level, String message, List<String> fields) {}

    private List<Line> written() {
        return lines.list.stream()
                .map(event -> new Line(
                        event.getLevel(),
                        event.getMessage(),
                        Arrays.stream(event.getArgumentArray())
                                .map(Object::toString)
                                .toList()))
                .toList();
    }

    private static Line lineOf(String address) {
        return new Line(Level.WARN, "requests refused, address above its limit", List.of("client.address=" + address));
    }

    @Test
    void anAddressIsWrittenOnceUntilTheIntervalHasPassed() {
        RefusedAddressLog log = refusedAddressLog(100);

        log.recordRefusal(FIRST);
        log.recordRefusal(FIRST);
        advance(Duration.ofSeconds(60).minusNanos(1));
        log.recordRefusal(FIRST);
        assertThat(written()).containsExactly(lineOf("203.0.113.1"));

        advance(Duration.ofNanos(1));
        log.recordRefusal(FIRST);

        assertThat(written()).containsExactly(lineOf("203.0.113.1"), lineOf("203.0.113.1"));
    }

    @Test
    void eachAddressHasItsOwnLine() {
        RefusedAddressLog log = refusedAddressLog(100);

        log.recordRefusal(FIRST);
        log.recordRefusal(THIRD);

        assertThat(written()).containsExactly(lineOf("203.0.113.1"), lineOf("2001:db8:0:0:0:0:0:3"));
    }

    @Test
    void whenFullANewAddressWaitsForAnIntervalToEndRatherThanForgettingOne() {
        RefusedAddressLog log = refusedAddressLog(2);
        log.recordRefusal(FIRST);
        advance(Duration.ofSeconds(30));
        log.recordRefusal(SECOND);

        log.recordRefusal(THIRD);
        log.recordRefusal(FIRST);

        assertThat(written()).containsExactly(lineOf("203.0.113.1"), lineOf("203.0.113.2"));
        assertThat(log.countRememberedAddresses()).isEqualTo(2);

        advance(Duration.ofSeconds(30));
        log.recordRefusal(THIRD);
        log.recordRefusal(SECOND);

        assertThat(written())
                .containsExactly(lineOf("203.0.113.1"), lineOf("203.0.113.2"), lineOf("2001:db8:0:0:0:0:0:3"));
        assertThat(log.countRememberedAddresses()).isEqualTo(2);
    }

    @Test
    void refusalsArrivingTogetherWriteEachRememberedAddressOnce() throws Exception {
        RefusedAddressLog log = refusedAddressLog(1_000);
        List<InetAddress> addresses = IntStream.range(0, 2_000)
                .mapToObj(number -> InetAddress.ofLiteral("10.0." + number / 256 + "." + number % 256))
                .toList();
        int threads = 8;
        CyclicBarrier released = new CyclicBarrier(threads);

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> floods = IntStream.range(0, threads)
                    .<Future<?>>mapToObj(number -> executor.submit(() -> {
                        released.await(10, TimeUnit.SECONDS);
                        addresses.forEach(log::recordRefusal);
                        return null;
                    }))
                    .toList();
            for (Future<?> flood : floods) {
                flood.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(written()).hasSize(1_000).doesNotHaveDuplicates();
        assertThat(log.countRememberedAddresses()).isEqualTo(1_000);
    }

    @Test
    void anAddressWrittenAgainStartsANewInterval() {
        RefusedAddressLog log = refusedAddressLog(2);
        log.recordRefusal(FIRST);
        advance(Duration.ofSeconds(60));
        log.recordRefusal(FIRST);
        advance(Duration.ofSeconds(59));

        log.recordRefusal(FIRST);

        assertThat(written()).containsExactly(lineOf("203.0.113.1"), lineOf("203.0.113.1"));
        assertThat(log.countRememberedAddresses()).isEqualTo(1);
    }
}
