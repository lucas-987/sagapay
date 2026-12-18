package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The query that the load run uses to snapshot the ledger, run against the real schema: a
 * migration that changes a table or a column it reads fails here, not in the middle of a run.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class LoadSnapshotQueryTest {

    private static final Path SNAPSHOT_QUERY =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/load/snapshot.sql");

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void emptyTheLedger() {
        jdbc.update("DELETE FROM postings");
        jdbc.update("DELETE FROM accounts");
    }

    @Test
    @DisplayName("The snapshot holds the balance of each account, the balances and the postings of each currency")
    void theSnapshotHoldsBalancesAndPostingTotalsPerCurrency() throws IOException {
        jdbc.update("INSERT INTO accounts (id, handle, display_name, currency, balance) VALUES"
                + " ('00000000-0000-4000-d000-000000000001', 'snap-a', 'A', 'EUR', 10.5),"
                + " ('00000000-0000-4000-d000-000000000002', 'snap-b', 'B', 'EUR', 4),"
                + " ('00000000-0000-4000-d000-000000000003', 'snap-c', 'C', 'USD', 0)");
        jdbc.update("INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount) VALUES"
                + " (gen_random_uuid(), '00000000-0000-4000-d000-000000000001', 't1', 'DEBIT', 2.25),"
                + " (gen_random_uuid(), '00000000-0000-4000-d000-000000000002', 't1', 'CREDIT', 2.25),"
                + " (gen_random_uuid(), '00000000-0000-4000-d000-000000000001', 't2', 'DEBIT', 1)");

        String answer = jdbc.queryForObject(Files.readString(SNAPSHOT_QUERY), String.class);

        JsonNode expected = JsonMapper.builder().build().readTree("""
                        {
                          "balances": {
                            "00000000-0000-4000-d000-000000000001": {"currency": "EUR", "balance": "10.5000"},
                            "00000000-0000-4000-d000-000000000002": {"currency": "EUR", "balance": "4.0000"},
                            "00000000-0000-4000-d000-000000000003": {"currency": "USD", "balance": "0.0000"}
                          },
                          "balanceTotals": {"EUR": "14.5000", "USD": "0.0000"},
                          "postingTotals": {"EUR": {"debit": "3.2500", "credit": "2.2500", "count": 3}}
                        }
                        """);
        assertThat(JsonMapper.builder().build().readTree(answer)).isEqualTo(expected);
    }

    @Test
    @DisplayName("The snapshot of an empty ledger holds empty sections")
    void theSnapshotOfAnEmptyLedgerHoldsEmptySections() throws IOException {
        String answer = jdbc.queryForObject(Files.readString(SNAPSHOT_QUERY), String.class);

        assertThat(JsonMapper.builder().build().readTree(answer))
                .isEqualTo(JsonMapper.builder()
                        .build()
                        .readTree("{\"balances\": {}, \"balanceTotals\": {}, \"postingTotals\": {}}"));
    }
}
