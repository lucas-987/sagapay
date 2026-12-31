package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.config.OutboxProperties;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class OutgoingTransferEventPostgresAdapterPurgeTest {

    private static final Instant LIMIT = Instant.parse("2026-12-17T12:00:00Z");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransferEventOutboxJpaRepository repository;

    @Autowired
    private TransactionTemplate transaction;

    @BeforeEach
    @AfterEach
    void emptyTheOutbox() {
        jdbcTemplate.update("delete from outbox");
    }

    private int purge(int limit) {
        return new OutgoingTransferEventPostgresAdapter(
                        repository, mock(AvroEventEncoder.class), mock(Tracer.class), mock(OutboxProperties.class))
                .purgeTransferEvents(LIMIT, limit);
    }

    private UUID storedAt(Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload, created_at)"
                        + " values (?, 'Transfer', gen_random_uuid(), 'sender', 'TransferInitiated.v1', ''::bytea, ?)",
                id,
                createdAt.atOffset(ZoneOffset.UTC));
        return id;
    }

    private List<UUID> remainingRows() {
        return jdbcTemplate.queryForList("select id from outbox order by created_at", UUID.class);
    }

    @ParameterizedTest(name = "a row {0} microseconds after the limit of the retention period is deleted: {1}")
    @CsvSource({"-1, true", "0, false", "1, false"})
    void onlyARowOlderThanTheRetentionPeriodIsDeleted(long microsecondsAfterTheLimit, boolean deleted) {
        UUID row = storedAt(LIMIT.plus(microsecondsAfterTheLimit, ChronoUnit.MICROS));

        assertThat(purge(100)).isEqualTo(deleted ? 1 : 0);

        assertThat(remainingRows()).isEqualTo(deleted ? List.of() : List.of(row));
    }

    @Test
    void aRunDeletesNoMoreThanOneBatchOfTheOldestRows() {
        UUID third = storedAt(LIMIT.minusSeconds(1));
        storedAt(LIMIT.minusSeconds(3));
        storedAt(LIMIT.minusSeconds(2));
        UUID recent = storedAt(LIMIT.plus(3, ChronoUnit.DAYS));

        assertThat(purge(2)).isEqualTo(2);
        assertThat(remainingRows()).containsExactly(third, recent);

        assertThat(purge(2)).isEqualTo(1);
        assertThat(remainingRows()).containsExactly(recent);
    }

    // Rolled back with the test transaction, which the role does not outlive.
    @Test
    void theRuntimeRoleOfTheServiceCanDeleteTheExpiredRows() {
        storedAt(LIMIT.minusSeconds(1));
        jdbcTemplate.execute("set local role orchestrator_app");

        purge(100);

        assertThat(remainingRows()).isEmpty();
    }

    // Committed transactions: two instances only meet on rows both can see.
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void anInstanceDoesNotWaitForTheRowsAnotherOneIsDeleting() {
        storedAt(LIMIT.minusSeconds(5));
        storedAt(LIMIT.minusSeconds(4));
        storedAt(LIMIT.minusSeconds(3));
        storedAt(LIMIT.minusSeconds(2));
        UUID newest = storedAt(LIMIT.minusSeconds(1));

        transaction.executeWithoutResult(status -> {
            purge(2);

            assertThat(CompletableFuture.runAsync(() -> purge(2))).succeedsWithin(Duration.ofSeconds(10));
        });

        assertThat(remainingRows()).containsExactly(newest);
    }
}
