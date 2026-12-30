package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The relay's own SQL on {@code outbox} and {@code outbox_quarantine}. The writer shares only those
 * tables.
 */
@Component
class TransferEventOutboxTable {

    // Each service has its own database, so this only has to differ from its other advisory locks.
    private static final long PUBLISHER_LOCK = 1;

    private final JdbcClient jdbc;

    TransferEventOutboxTable(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Held until the surrounding transaction ends, even on a crash.
     * @return false when another instance is publishing. */
    boolean tryLockPublisher() {
        return jdbc.sql("select pg_try_advisory_xact_lock(:lockId)")
                .param("lockId", PUBLISHER_LOCK)
                .query(Boolean.class)
                .single();
    }

    /** Oldest first, without the rows of a quarantined key. */
    List<PublishableEvent> listPublishable(int limit) {
        return jdbc.sql("""
                        select o.id, o.aggregate_id, o.partition_key, o.event_type, o.payload, o.traceparent, o.created_at
                        from outbox o
                        where o.published_at is null
                          and not exists (select 1 from outbox_quarantine q where q.partition_key = o.partition_key)
                        order by o.created_at, o.id
                        limit :limit
                        """)
                .param("limit", limit)
                .query((rs, row) -> new PublishableEvent(
                        rs.getObject("id", UUID.class),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("partition_key"),
                        rs.getString("event_type"),
                        rs.getBytes("payload"),
                        rs.getString("traceparent"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    void markPublished(UUID id) {
        jdbc.sql("update outbox set published_at = now() where id = :id and published_at is null")
                .param("id", id)
                .update();
    }

    void quarantine(String partitionKey, UUID outboxId, String reason) {
        jdbc.sql("""
                        insert into outbox_quarantine (partition_key, outbox_id, reason)
                        values (:partitionKey, :outboxId, :reason)
                        on conflict (partition_key) do nothing
                        """)
                .param("partitionKey", partitionKey)
                .param("outboxId", outboxId)
                .param("reason", reason)
                .update();
    }

    /** 0 when nothing is waiting. */
    double oldestPublishableAgeSeconds() {
        return jdbc.sql("""
                        select coalesce(extract(epoch from now() - min(o.created_at)), 0) from outbox o
                        where o.published_at is null
                          and not exists (select 1 from outbox_quarantine q where q.partition_key = o.partition_key)
                        """).query(Double.class).single();
    }

    long countQuarantinedKeys() {
        return jdbc.sql("select count(*) from outbox_quarantine")
                .query(Long.class)
                .single();
    }
}
