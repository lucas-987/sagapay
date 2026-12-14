package dev.treyer.sagapay.orchestrator.adapter.out.metrics.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
class TransferMetricsMicrometerAdapter implements TransferMetricsPort {

    private final Counter confirmationWindowShortened;

    TransferMetricsMicrometerAdapter(MeterRegistry registry) {
        this.confirmationWindowShortened = registry.counter("saga.confirmation.window.shortened");
    }

    @Override
    public void markConfirmationWindowShortened() {
        confirmationWindowShortened.increment();
    }
}
