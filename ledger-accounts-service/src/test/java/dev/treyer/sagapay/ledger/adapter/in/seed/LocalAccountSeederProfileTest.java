package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class LocalAccountSeederProfileTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("Without the local profile there is no seeder and no account is created")
    void withoutTheLocalProfileThereIsNoSeederAndNoAccount() {
        assertThat(context.getBeanNamesForType(LocalAccountSeeder.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Integer.class))
                .isZero();
    }
}
