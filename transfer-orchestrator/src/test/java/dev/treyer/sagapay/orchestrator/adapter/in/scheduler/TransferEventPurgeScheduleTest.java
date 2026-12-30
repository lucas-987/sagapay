package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The purge as the service runs it, with the retention period it ships. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "outbox.purge.interval-ms=100")
class TransferEventPurgeScheduleTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void theServiceDeletesTheRowsOlderThanThreeDaysOnItsOwn() {
        UUID expired = UUID.randomUUID();
        UUID recent = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload, created_at) values"
                        + " (?, 'Transfer', gen_random_uuid(), 'sender', 'TransferInitiated.v1', ''::bytea,"
                        + " now() - interval '3 days 1 hour'),"
                        + " (?, 'Transfer', gen_random_uuid(), 'sender', 'TransferInitiated.v1', ''::bytea,"
                        + " now() - interval '2 days 23 hours')",
                expired,
                recent);

        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("select id from outbox", UUID.class))
                        .isEqualTo(List.of(recent)));
    }
}
