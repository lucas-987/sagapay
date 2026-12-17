package dev.treyer.sagapay.ledger.adapter.out.metrics.micrometer;

import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Read from the database at each scrape, so the gauge has a gap, not a stale value, while the
 * ledger or its database is down: the registry reports NaN when the read fails. */
@Component
class BalanceMetricsMicrometerAdapter {

    BalanceMetricsMicrometerAdapter(MeterRegistry registry, AccountStorePort accounts) {
        Gauge.builder(
                        "balance.accounts",
                        accounts,
                        store -> store.computeTotalBalance().doubleValue())
                .register(registry);
    }
}
