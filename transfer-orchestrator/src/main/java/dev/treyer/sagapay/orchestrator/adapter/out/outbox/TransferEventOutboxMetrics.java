package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Read from the database at each scrape: only the instance holding the publisher lock could keep
 * them up to date in memory, and a stalled outbox is exactly when no instance publishes. */
@Component
class TransferEventOutboxMetrics {

    TransferEventOutboxMetrics(MeterRegistry registry, TransferEventOutboxTable outbox) {
        Gauge.builder("outbox.oldest.unpublished.age", outbox, TransferEventOutboxTable::oldestPublishableAgeSeconds)
                .baseUnit("seconds")
                .register(registry);
        Gauge.builder("outbox.quarantined.keys", outbox, TransferEventOutboxTable::countQuarantinedKeys)
                .register(registry);
    }
}
