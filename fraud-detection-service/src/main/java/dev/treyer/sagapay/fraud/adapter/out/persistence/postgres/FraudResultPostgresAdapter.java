package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Types;
import java.util.Optional;

@Component
class FraudResultPostgresAdapter implements FraudResultPublishingPort {

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;
    private final Tracer tracer;

    FraudResultPostgresAdapter(JdbcClient jdbc, JsonMapper jsonMapper, Tracer tracer) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
        this.tracer = tracer;
    }

    @Override
    public void enqueue(OutgoingFraudResultEvent result) {
        FraudResultOutboxRow row =
                FraudResultOutboxRow.fromOutgoingFraudResultEvent(result, jsonMapper, findCurrentTraceparent());
        jdbc.sql("""
                        insert into outbox (id, aggregate_type, aggregate_id, event_type, payload, traceparent)
                        values (:id, :aggregateType, :aggregateId, :eventType, cast(:payload as jsonb), :traceparent)
                        """)
                .param("id", row.getId())
                .param("aggregateType", row.getAggregateType())
                .param("aggregateId", row.getAggregateId())
                .param("eventType", row.getEventType())
                .param("payload", row.getPayload())
                .param("traceparent", row.getTraceparent(), Types.VARCHAR)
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
