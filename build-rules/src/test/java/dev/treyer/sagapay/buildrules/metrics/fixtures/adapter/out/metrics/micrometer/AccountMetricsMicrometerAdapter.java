package dev.treyer.sagapay.buildrules.metrics.fixtures.adapter.out.metrics.micrometer;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

class AccountMetricsMicrometerAdapter {

    private final Counter accountRegistered;

    AccountMetricsMicrometerAdapter(MeterRegistry registry) {
        this.accountRegistered = registry.counter("account.registered");
    }

    void markAccountRegistered() {
        accountRegistered.increment();
    }
}
