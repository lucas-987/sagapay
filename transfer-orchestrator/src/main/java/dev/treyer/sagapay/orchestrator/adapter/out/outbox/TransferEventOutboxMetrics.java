package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/** Read from the database at each scrape: only the instance holding the publisher lock could keep
 * them up to date in memory, and a stalled outbox is exactly when no instance publishes. The
 * {@code outbox} tag names the events this outbox carries, so an alert says which outbox stalls. */
@Component
class TransferEventOutboxMetrics implements MeterBinder {

    private static final String OLDEST_UNPUBLISHED_AGE_METER = "outbox.oldest.unpublished.age";
    private static final String QUARANTINED_KEYS_METER = "outbox.quarantined.keys";
    private static final String OUTBOX_TAG = "outbox";
    private static final String OUTBOX_NAME = "transfer-events";

    private final TransferEventOutboxTable outbox;

    TransferEventOutboxMetrics(TransferEventOutboxTable outbox) {
        this.outbox = outbox;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder(OLDEST_UNPUBLISHED_AGE_METER, outbox, TransferEventOutboxTable::oldestPublishableAgeSeconds)
                .baseUnit("seconds")
                .tag(OUTBOX_TAG, OUTBOX_NAME)
                .register(registry);
        Gauge.builder(QUARANTINED_KEYS_METER, outbox, TransferEventOutboxTable::countQuarantinedKeys)
                .tag(OUTBOX_TAG, OUTBOX_NAME)
                .register(registry);
    }
}
