package dev.treyer.sagapay.gateway.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/** The gateway's source of elapsed time, moved by the test instead of the machine. */
public final class ManualNanoClock implements LongSupplier {

    private final AtomicLong nanoTime = new AtomicLong();

    @Override
    public long getAsLong() {
        return nanoTime.get();
    }

    public void advance(Duration duration) {
        nanoTime.addAndGet(duration.toNanos());
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Configuration {

        @Bean
        @Primary
        ManualNanoClock manualNanoClock() {
            return new ManualNanoClock();
        }
    }
}
