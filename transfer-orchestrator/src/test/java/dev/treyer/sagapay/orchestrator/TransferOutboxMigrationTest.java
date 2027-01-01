package dev.treyer.sagapay.orchestrator;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@Testcontainers
class TransferOutboxMigrationTest {

    private static final String REFUSAL =
            "the outbox holds events that are not published: let the relay publish them first";

    // A database per test: each one leaves its outbox in a different state.
    @Container
    private final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"));

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToTheRelaySchema() {
        flywayUpTo("5").migrate();
        jdbc = new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    private Flyway flywayUpTo(String version) {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .placeholders(Map.of("orchestratorAppUsername", "app", "orchestratorAppPassword", "secret"))
                .target(version)
                .load();
    }

    private UUID stored(String publishedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload, published_at)"
                        + " values (?, 'Transfer', gen_random_uuid(), 'sender', 'Stored', '{}'::jsonb, " + publishedAt
                        + ")",
                id);
        return id;
    }

    private List<String> outboxColumnsAndTypes() {
        return jdbc.queryForList(
                "select column_name || ' ' || data_type from information_schema.columns"
                        + " where table_name = 'outbox' and column_name in ('payload', 'published_at') order by 1",
                String.class);
    }

    private int storedRows() {
        return jdbc.queryForObject("select count(*) from outbox", Integer.class);
    }

    @Test
    @DisplayName("An event the relay has not published stops the upgrade and leaves the outbox as it was")
    void anUnpublishedEventStopsTheUpgrade() {
        stored("null");

        assertThatThrownBy(() -> flywayUpTo("latest").migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(REFUSAL);

        assertThat(storedRows()).isEqualTo(1);
        assertThat(outboxColumnsAndTypes()).containsExactly("payload jsonb", "published_at timestamp with time zone");
    }

    @Test
    @DisplayName("A quarantined key stops the upgrade")
    void aQuarantinedKeyStopsTheUpgrade() {
        UUID row = stored("now()");
        jdbc.update("insert into outbox_quarantine (partition_key, outbox_id, reason) values ('sender', ?, 'x')", row);

        assertThatThrownBy(() -> flywayUpTo("latest").migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(REFUSAL);

        assertThat(storedRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("An outbox whose rows are all published is emptied and takes the bytes Kafka receives")
    void aPublishedOutboxIsEmptiedAndTakesBytes() {
        stored("now()");

        flywayUpTo("latest").migrate();

        assertThat(storedRows()).isZero();
        assertThat(outboxColumnsAndTypes()).containsExactly("payload bytea");
        assertThat(jdbc.queryForObject("select to_regclass('outbox_quarantine')::text", String.class))
                .isNull();
    }

    @Test
    @DisplayName("An event being stored while the upgrade starts is waited for, and stops it")
    void anEventOfATransactionStillOpenStopsTheUpgradeOnceItCommits() throws Exception {
        // The connection closes first, which releases its lock whatever happens before the executor closes.
        try (ExecutorService upgrade = Executors.newSingleThreadExecutor();
                Connection relay = postgres.createConnection("");
                Statement statement = relay.createStatement()) {
            relay.setAutoCommit(false);
            statement.executeUpdate(
                    "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload)"
                            + " values (gen_random_uuid(), 'Transfer', gen_random_uuid(), 'sender', 'Stored', '{}')");
            Future<?> migration = upgrade.submit(() -> flywayUpTo("latest").migrate());
            await().atMost(Duration.ofSeconds(30))
                    .until(() -> jdbc.queryForObject(
                                    "select count(*) from pg_locks where relation = 'outbox'::regclass and not granted",
                                    Integer.class)
                            == 1);

            relay.commit();

            assertThatThrownBy(() -> migration.get(30, TimeUnit.SECONDS)).hasMessageContaining(REFUSAL);
        }
        assertThat(storedRows()).isEqualTo(1);
    }
}
