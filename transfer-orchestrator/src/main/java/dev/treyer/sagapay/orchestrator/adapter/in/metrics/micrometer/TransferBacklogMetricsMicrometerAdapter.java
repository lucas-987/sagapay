package dev.treyer.sagapay.orchestrator.adapter.in.metrics.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.in.ComputeUnsettledTransferCountByStatusQuery;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;

/**
 * A scrape asks the orchestrator how many transfers wait, as a request would: the gauge is a
 * driving adapter. Read from the database at each scrape: a count kept in memory would be lost on a
 * restart and wrong on every instance but the one that moved the transfer.
 */
@Component
class TransferBacklogMetricsMicrometerAdapter implements MeterBinder {

    private static final String UNSETTLED_TRANSFERS_METER = "transfer.unsettled";
    private static final String STATUS_TAG = "status";

    private final ComputeUnsettledTransferCountByStatusQuery computeUnsettledTransferCountByStatusQuery;

    TransferBacklogMetricsMicrometerAdapter(
            ComputeUnsettledTransferCountByStatusQuery computeUnsettledTransferCountByStatusQuery) {
        this.computeUnsettledTransferCountByStatusQuery = computeUnsettledTransferCountByStatusQuery;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Arrays.stream(TransferStatus.values())
                .filter(status -> !status.isSettled())
                .forEach(status -> Gauge.builder(
                                UNSETTLED_TRANSFERS_METER,
                                computeUnsettledTransferCountByStatusQuery,
                                query -> query.computeUnsettledTransferCountByStatus()
                                        .getOrDefault(status, 0L))
                        .tag(STATUS_TAG, status.name().toLowerCase(Locale.ROOT))
                        .register(registry));
    }
}
