package dev.treyer.sagapay.buildrules.metrics.fixtures.domain;

import io.micrometer.core.instrument.MeterRegistry;

public record AccountTally(MeterRegistry registry) {}
