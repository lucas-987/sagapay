package dev.treyer.sagapay.orchestrator.adapter.out.metrics.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
class TransferMetricsMicrometerAdapter implements TransferMetricsPort {

    private final Counter confirmationWindowShortened;
    private final Counter transferPosted;
    private final Counter transferFailed;

    TransferMetricsMicrometerAdapter(MeterRegistry registry) {
        this.confirmationWindowShortened = registry.counter("confirmation.window.shortened");
        // Both outcomes from the start: a counter created on its first settlement is absent from the
        // scrape until then, which a rate over it reads as no data rather than no settlement.
        this.transferPosted = settledCounter(registry, TransferStatus.POSTED);
        this.transferFailed = settledCounter(registry, TransferStatus.FAILED);
    }

    private static Counter settledCounter(MeterRegistry registry, TransferStatus settledStatus) {
        return registry.counter(
                "transfer.settled", "outcome", settledStatus.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public void markConfirmationWindowShortened() {
        confirmationWindowShortened.increment();
    }

    @Override
    public void markTransferPosted() {
        transferPosted.increment();
    }

    @Override
    public void markTransferFailed() {
        transferFailed.increment();
    }
}
