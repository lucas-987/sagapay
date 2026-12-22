package dev.treyer.sagapay.buildrules.metrics.fixtures.adapter.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/** A binder, whose meters exist only once it is bound. */
class AccountOutboxMetrics implements MeterBinder {

    private final AccountOutboxTable outbox;

    AccountOutboxMetrics(AccountOutboxTable outbox) {
        this.outbox = outbox;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("outbox.quarantined.keys", outbox, AccountOutboxTable::countQuarantinedKeys)
                .register(registry);
    }
}
