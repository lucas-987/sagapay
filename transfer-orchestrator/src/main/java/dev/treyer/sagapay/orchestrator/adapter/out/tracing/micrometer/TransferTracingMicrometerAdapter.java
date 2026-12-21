package dev.treyer.sagapay.orchestrator.adapter.out.tracing.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferFollowUp;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTracingPort;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class TransferTracingMicrometerAdapter implements TransferTracingPort {

    // The same key as the logs' transfer id field, so a transfer's logs and trace join on it.
    private static final String TRANSFER_ID_ATTRIBUTE = "transfer.id";

    private final Tracer tracer;

    TransferTracingMicrometerAdapter(Tracer tracer) {
        this.tracer = tracer;
    }

    // A root span even when a trace is current: the run's trace must not hold a transfer's follow-up.
    @Override
    public void runInOwnTrace(TransferFollowUp followUp, UUID transferId, Runnable action) {
        Span span = tracer.spanBuilder()
                .setNoParent()
                .name(spanNameOf(followUp))
                .tag(TRANSFER_ID_ATTRIBUTE, transferId.toString())
                .start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            action.run();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    private static String spanNameOf(TransferFollowUp followUp) {
        return switch (followUp) {
            case RESUMPTION -> "transfer-resumption";
            case EXPIRY -> "transfer-expiry";
        };
    }
}
