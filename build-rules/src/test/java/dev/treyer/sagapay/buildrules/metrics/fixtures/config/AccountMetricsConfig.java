package dev.treyer.sagapay.buildrules.metrics.fixtures.config;

import io.micrometer.core.instrument.binder.MeterBinder;

/** Hands out a binder that nothing binds: it names no registry and declares no meter by itself. */
class AccountMetricsConfig {

    MeterBinder accountMeters() {
        return registry -> {};
    }
}
