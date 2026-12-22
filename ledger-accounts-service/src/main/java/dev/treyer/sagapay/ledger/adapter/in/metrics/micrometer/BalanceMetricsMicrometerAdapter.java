package dev.treyer.sagapay.ledger.adapter.in.metrics.micrometer;

import dev.treyer.sagapay.ledger.application.port.in.ComputeTotalBalanceQuery;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/**
 * A scrape asks the ledger for its total balance, as a request would: the gauge is a driving
 * adapter. Read at each scrape, so the gauge has a gap, not a stale value, while the ledger or its
 * database is down: the registry reports NaN when the read fails.
 */
@Component
class BalanceMetricsMicrometerAdapter implements MeterBinder {

    private static final String ACCOUNTS_BALANCE_METER = "balance.accounts";

    private final ComputeTotalBalanceQuery computeTotalBalanceQuery;

    BalanceMetricsMicrometerAdapter(ComputeTotalBalanceQuery computeTotalBalanceQuery) {
        this.computeTotalBalanceQuery = computeTotalBalanceQuery;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder(
                        ACCOUNTS_BALANCE_METER,
                        computeTotalBalanceQuery,
                        query -> query.computeTotalBalance().doubleValue())
                .register(registry);
    }
}
