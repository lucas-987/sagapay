package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventOutboxPort;
import dev.treyer.sagapay.orchestrator.config.OutboxProperties;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.apache.avro.specific.SpecificRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;

@Component
class OutgoingTransferEventPostgresAdapter implements OutgoingTransferEventPublishingPort, TransferEventOutboxPort {

    private final TransferEventOutboxJpaRepository repository;
    private final AvroEventEncoder encoder;
    private final Tracer tracer;
    private final int maxPayloadBytes;

    OutgoingTransferEventPostgresAdapter(
            TransferEventOutboxJpaRepository repository,
            @Qualifier("transferEventEncoder") AvroEventEncoder encoder,
            Tracer tracer,
            OutboxProperties properties) {
        this.repository = repository;
        this.encoder = encoder;
        this.tracer = tracer;
        this.maxPayloadBytes = properties.maxPayloadBytes();
    }

    // Encoded here, in the caller's transaction: what is stored is what is published, and an event
    // that cannot be encoded or is too large undoes the change it reports.
    @Override
    public void enqueue(OutgoingTransferEvent event) {
        SpecificRecord record = TransferEventPayloadMapper.payloadFromOutgoingTransferEvent(event);
        String eventType = CloudEventHeaders.getEventType(record.getSchema());
        byte[] payload = encoder.encode(record);
        if (payload.length > maxPayloadBytes) {
            throw new TransferEventPayloadTooLargeException(eventType, payload.length, maxPayloadBytes);
        }
        repository.save(
                TransferEventOutboxRow.fromOutgoingTransferEvent(event, eventType, payload, findCurrentTraceparent()));
    }

    @Override
    public int purgeTransferEvents(Instant storedBefore, int limit) {
        return repository.deleteOldestStoredBefore(storedBefore, limit);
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
