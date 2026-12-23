package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class OutboxQuarantineGrantsTest {

    private static final String INSERT_OUTBOX =
            "insert into outbox (aggregate_type, aggregate_id, partition_key, event_type, payload)"
                    + " values ('Transfer', gen_random_uuid(), 'sender', 'TransferInitiated', '{}'::jsonb)"
                    + " returning id";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // Rolled back with the test transaction.
    private void actAsRuntimeRole() {
        jdbcTemplate.execute("set local role orchestrator_app");
    }

    @Test
    void runtimeRoleCanQuarantineAKey() {
        actAsRuntimeRole();
        UUID row = jdbcTemplate.queryForObject(INSERT_OUTBOX, UUID.class);

        int inserted = jdbcTemplate.update(
                "insert into outbox_quarantine (partition_key, outbox_id, reason) values ('sender', ?, 'too large')",
                row);

        assertThat(inserted).isEqualTo(1);
    }

    @Test
    void runtimeRoleCannotReleaseAQuarantinedKey() {
        actAsRuntimeRole();

        assertThatThrownBy(() -> jdbcTemplate.update("delete from outbox_quarantine"))
                .rootCause()
                .hasMessageContaining("permission denied");
    }
}
