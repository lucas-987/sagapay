package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The relay's SQL against a real PostgreSQL: the locks and the {@code not exists} need the engine. */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class TransferEventOutboxTableTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private JdbcTemplate jdbc;

    private TransferEventOutboxTable outbox;

    @BeforeEach
    void readTheTableThroughTheRelayQueries() {
        outbox = new TransferEventOutboxTable(JdbcClient.create(jdbc));
    }

    private UUID insert(UUID aggregateId, String key, String eventType, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload, created_at)"
                        + " values (?, 'Transfer', ?, ?, ?, cast(? as jsonb), ?)",
                id,
                aggregateId,
                key,
                eventType,
                "{\"transferId\":\"" + aggregateId + "\"}",
                java.sql.Timestamp.from(createdAt));
        return id;
    }

    private boolean isPublished(UUID id) {
        return jdbc.queryForObject("select published_at is not null from outbox where id = ?", Boolean.class, id);
    }

    @Test
    void aPublishableRowIsReadWithItsStoredFields() {
        UUID aggregateId = UUID.randomUUID();
        UUID id = insert(aggregateId, "sender-1", "TransferInitiated", Instant.now());

        List<PublishableEvent> found = outbox.listPublishable(10);

        assertThat(found).hasSize(1);
        PublishableEvent event = found.getFirst();
        assertThat(event.id()).isEqualTo(id);
        assertThat(event.aggregateId()).isEqualTo(aggregateId);
        assertThat(event.partitionKey()).isEqualTo("sender-1");
        assertThat(event.eventType()).isEqualTo("TransferInitiated");
        // Parsed: PostgreSQL writes jsonb in its own spacing.
        assertThat(JSON.readTree(event.payload())).isEqualTo(JSON.readTree("{\"transferId\":\"" + aggregateId + "\"}"));
    }

    @Test
    void listPublishableReturnsTheOldestUnpublishedRowsUpToTheLimit() {
        Instant now = Instant.now();
        UUID published = insert(UUID.randomUUID(), "a", "TransferInitiated", now.minusSeconds(30));
        UUID older = insert(UUID.randomUUID(), "b", "TransferInitiated", now.minusSeconds(20));
        UUID newer = insert(UUID.randomUUID(), "c", "TransferInitiated", now.minusSeconds(10));
        insert(UUID.randomUUID(), "d", "TransferInitiated", now);
        outbox.markPublished(published);

        List<PublishableEvent> found = outbox.listPublishable(2);

        assertThat(found).extracting(PublishableEvent::id).containsExactly(older, newer);
    }

    @Test
    void aQuarantinedKeyLeavesThePublishableRowsTheAgeAndCountsOnce() {
        Instant now = Instant.now();
        UUID stuck = insert(UUID.randomUUID(), "stuck", "TransferInitiated", now.minusSeconds(3600));
        insert(UUID.randomUUID(), "stuck", "TransferInitiated", now.minusSeconds(3500));
        UUID healthy = insert(UUID.randomUUID(), "healthy", "TransferInitiated", now.minusSeconds(100));

        outbox.quarantine("stuck", stuck, "too large");
        outbox.quarantine("stuck", stuck, "too large");

        assertThat(outbox.listPublishable(100)).extracting(PublishableEvent::id).containsExactly(healthy);
        assertThat(outbox.countQuarantinedKeys()).isEqualTo(1);
        assertThat(outbox.oldestPublishableAgeSeconds()).isBetween(100.0, 1000.0);
        assertThat(jdbc.queryForObject(
                        "select reason from outbox_quarantine where partition_key = 'stuck'", String.class))
                .isEqualTo("too large");
    }

    @Test
    void theAgeOfAnEmptyOutboxIsZero() {
        assertThat(outbox.oldestPublishableAgeSeconds()).isZero();
    }

    @Test
    void thePublisherLockIsGrantedToTheCallerHoldingIt() {
        assertThat(outbox.tryLockPublisher()).isTrue();
    }

    @Test
    void markPublishedSetsThePublicationInstantOnce() {
        UUID id = insert(UUID.randomUUID(), "a", "TransferInitiated", Instant.now());
        jdbc.update("update outbox set published_at = timestamptz '2026-01-01 00:00:00+00' where id = ?", id);

        outbox.markPublished(id);

        assertThat(jdbc.queryForObject(
                        "select published_at = timestamptz '2026-01-01 00:00:00+00' from outbox where id = ?",
                        Boolean.class,
                        id))
                .isTrue();
    }

    @Test
    void markPublishedPublishesAnUnpublishedRow() {
        UUID id = insert(UUID.randomUUID(), "a", "TransferInitiated", Instant.now());

        outbox.markPublished(id);

        assertThat(isPublished(id)).isTrue();
    }
}
