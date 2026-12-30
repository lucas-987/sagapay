package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultOutboxPort;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.config.OutboxProperties;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.apache.avro.specific.SpecificRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

@Component
class FraudResultPostgresAdapter implements FraudResultPublishingPort, FraudResultOutboxPort {

    private final JdbcClient jdbc;
    private final AvroEventEncoder encoder;
    private final Tracer tracer;
    private final int maxPayloadBytes;

    FraudResultPostgresAdapter(
            JdbcClient jdbc,
            @Qualifier("fraudResultEncoder") AvroEventEncoder encoder,
            Tracer tracer,
            OutboxProperties properties) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.tracer = tracer;
        this.maxPayloadBytes = properties.maxPayloadBytes();
    }

    // Encoded here, in the caller's transaction: what is stored is what is published, and an event
    // that cannot be encoded or is too large undoes the decision it reports.
    @Override
    public void enqueue(OutgoingFraudResultEvent result) {
        SpecificRecord record = FraudResultPayloadMapper.payloadFromOutgoingFraudResultEvent(result);
        String eventType = CloudEventHeaders.getEventType(record.getSchema());
        byte[] payload = encoder.encode(record);
        if (payload.length > maxPayloadBytes) {
            throw new FraudResultPayloadTooLargeException(eventType, payload.length, maxPayloadBytes);
        }
        FraudResultOutboxRow row =
                FraudResultOutboxRow.fromOutgoingFraudResultEvent(result, eventType, payload, findCurrentTraceparent());
        jdbc.sql("""
                        insert into outbox (id, aggregate_type, aggregate_id, event_type, payload, traceparent)
                        values (:id, :aggregateType, :aggregateId, :eventType, :payload, :traceparent)
                        """)
                .param("id", row.getId())
                .param("aggregateType", row.getAggregateType())
                .param("aggregateId", row.getAggregateId())
                .param("eventType", row.getEventType())
                .param("payload", row.getPayload())
                .param("traceparent", row.getTraceparent(), Types.VARCHAR)
                .update();
    }

    // An array, so that the rows are picked once: a subquery joined to the delete may be run again
    // and pick more rows than the limit.
    @Override
    public int purgeFraudResults(Instant storedBefore, int limit) {
        return jdbc.sql("""
                        delete from outbox
                        where id = any (array(
                            select id from outbox
                            where created_at < :storedBefore
                            order by created_at
                            limit :limit
                            for update skip locked))
                        """)
                .param("storedBefore", storedBefore.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .update();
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
