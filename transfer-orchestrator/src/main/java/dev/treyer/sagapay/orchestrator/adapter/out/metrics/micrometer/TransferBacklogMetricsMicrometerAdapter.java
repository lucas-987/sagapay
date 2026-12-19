package dev.treyer.sagapay.orchestrator.adapter.out.metrics.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;

/** Read from the database at each scrape: a count kept in memory would be lost on a restart and
 * wrong on every instance but the one that moved the transfer. */
@Component
class TransferBacklogMetricsMicrometerAdapter {

    TransferBacklogMetricsMicrometerAdapter(MeterRegistry registry, TransferBacklogPort backlog) {
        Arrays.stream(TransferStatus.values())
                .filter(status -> !status.isSettled())
                .forEach(status -> Gauge.builder(
                                "transfer.unsettled",
                                backlog,
                                transfers -> transfers
                                        .computeUnsettledTransferCountByStatus()
                                        .getOrDefault(status, 0L))
                        .tag("status", status.name().toLowerCase(Locale.ROOT))
                        .register(registry));
    }
}
