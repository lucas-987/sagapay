package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class FraudResultPostgresAdapter implements FraudResultPublishingPort {

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;

    FraudResultPostgresAdapter(JdbcClient jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void enqueue(OutgoingFraudResultEvent result) {
        FraudResultOutboxRow row = FraudResultOutboxRow.fromOutgoingFraudResultEvent(result, jsonMapper);
        jdbc.sql("""
                        insert into outbox (id, aggregate_type, aggregate_id, event_type, payload)
                        values (:id, :aggregateType, :aggregateId, :eventType, cast(:payload as jsonb))
                        """)
                .param("id", row.getId())
                .param("aggregateType", row.getAggregateType())
                .param("aggregateId", row.getAggregateId())
                .param("eventType", row.getEventType())
                .param("payload", row.getPayload())
                .update();
    }
}
