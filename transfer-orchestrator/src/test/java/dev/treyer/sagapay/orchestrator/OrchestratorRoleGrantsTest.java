package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** What the runtime role of the service may do, and the indexes its statements rely on. */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class OrchestratorRoleGrantsTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void theRuntimeRoleCanDeleteFromNoOtherTableThanTheOutbox() {
        assertThat(jdbcTemplate.queryForList(
                        "select table_name from information_schema.role_table_grants"
                                + " where grantee = 'orchestrator_app' and privilege_type = 'DELETE'",
                        String.class))
                .containsExactly("outbox");
    }

    // The purge runs every few seconds on a large table: without this index each run reads it whole.
    @Test
    void theOutboxIsIndexedByTheAgeOfItsRows() {
        assertThat(jdbcTemplate.queryForList(
                        "select regexp_replace(indexdef, '^.* USING ', '') from pg_indexes"
                                + " where tablename = 'outbox' order by 1",
                        String.class))
                .containsExactly("btree (created_at)", "btree (id)");
    }
}
