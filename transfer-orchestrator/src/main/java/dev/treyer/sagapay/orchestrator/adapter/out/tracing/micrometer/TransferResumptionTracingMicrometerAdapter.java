package dev.treyer.sagapay.orchestrator.adapter.out.tracing.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferResumptionTracingPort;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class TransferResumptionTracingMicrometerAdapter implements TransferResumptionTracingPort {

    private static final String SPAN_NAME = "transfer-resumption";
    // The same key as the logs' transfer id field, so a transfer's logs and trace join on it.
    private static final String TRANSFER_ID_ATTRIBUTE = "transfer.id";

    private final Tracer tracer;

    TransferResumptionTracingMicrometerAdapter(Tracer tracer) {
        this.tracer = tracer;
    }

    // A root span even when a trace is current: the run's trace must not hold a transfer's resumption.
    @Override
    public void resumeInOwnTrace(UUID transferId, Runnable resumption) {
        Span span = tracer.spanBuilder()
                .setNoParent()
                .name(SPAN_NAME)
                .tag(TRANSFER_ID_ATTRIBUTE, transferId.toString())
                .start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            resumption.run();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
