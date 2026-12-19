package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;

@Component
class OutgoingTransferEventPostgresAdapter implements OutgoingTransferEventPublishingPort {

    private final TransferEventOutboxJpaRepository repository;
    private final JsonMapper jsonMapper;
    private final Tracer tracer;

    OutgoingTransferEventPostgresAdapter(
            TransferEventOutboxJpaRepository repository, JsonMapper jsonMapper, Tracer tracer) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
        this.tracer = tracer;
    }

    @Override
    public void enqueue(OutgoingTransferEvent event) {
        repository.save(TransferEventOutboxRow.fromOutgoingTransferEvent(event, jsonMapper, findCurrentTraceparent()));
    }

    private Optional<Traceparent> findCurrentTraceparent() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return Optional.empty();
        }
        TraceContext context = span.context();
        return Traceparent.findFor(context.traceId(), context.spanId(), Boolean.TRUE.equals(context.sampled()));
    }
}
