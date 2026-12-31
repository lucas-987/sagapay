package dev.treyer.sagapay.ledger;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An amount its currency cannot express could not be read back: the upgrade refuses to start on one. */
@Testcontainers
class LedgerAmountMigrationTest {

    /** The decimals the amount columns can hold. */
    private static final int COLUMN_DECIMALS = 4;

    private static final List<Currency> CURRENCIES = Currency.getAvailableCurrencies().stream()
            .sorted(Comparator.comparing(Currency::getCurrencyCode))
            .toList();

    // A database per test: each one stores its own amounts.
    @Container
    private final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"));

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToTheSchemaBeforeTheCheck() {
        flywayUpTo("5").migrate();
        jdbc = new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    private Flyway flywayUpTo(String version) {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .placeholders(Map.of("ledgerAppUsername", "app", "ledgerAppPassword", "secret"))
                .target(version)
                .load();
    }

    private static String refusal(int found) {
        return "the ledger holds " + found + " amount(s) with more decimals than their currency allows";
    }

    private UUID reservation(String amount) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into reservations (id, account_id, to_account_id, transfer_id, amount, expires_at)"
                        + " values (?, ?, gen_random_uuid(), 'transfer', ?, now())",
                id,
                account("EUR", "1.00"),
                new BigDecimal(amount));
        return id;
    }

    private UUID posting(String amount) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into postings (id, entry_group, account_id, transfer_id, leg, amount)"
                        + " values (?, gen_random_uuid(), ?, 'transfer', 'DEBIT', ?)",
                id,
                account("EUR", "1.00"),
                new BigDecimal(amount));
        return id;
    }

    static Stream<Arguments> storedAmounts() {
        return Stream.of(
                Arguments.argumentSet("a balance", "account", (Function<LedgerAmountMigrationTest, UUID>)
                        test -> test.account("EUR", "1.005")),
                Arguments.argumentSet("a reservation", "reservation", (Function<LedgerAmountMigrationTest, UUID>)
                        test -> test.reservation("1.005")),
                Arguments.argumentSet("a posting", "posting", (Function<LedgerAmountMigrationTest, UUID>)
                        test -> test.posting("1.005")));
    }

    private UUID account(String currency, String balance) {
        UUID id = UUID.randomUUID();
        insertAccount(id, new BigDecimal(balance), currency);
        return id;
    }

    private void insertAccount(UUID id, BigDecimal balance, String currency) {
        jdbc.update(
                "insert into accounts (id, handle, display_name, currency, balance) values (?, ?, 'Name', ?, ?)",
                id,
                id.toString(),
                currency,
                balance);
    }

    private int appliedMigrations() {
        return jdbc.queryForObject("select count(*) from flyway_schema_history", Integer.class);
    }

    private static int allowedDecimals(Currency currency) {
        int minorUnit = currency.getDefaultFractionDigits();
        return minorUnit < 0 ? COLUMN_DECIMALS : minorUnit;
    }

    private static BigDecimal amountWithDecimals(int decimals) {
        return decimals == 0 ? BigDecimal.ONE : BigDecimal.ONE.add(BigDecimal.ONE.movePointLeft(decimals));
    }

    @Test
    @DisplayName("An amount with all the decimals of its currency lets the upgrade through, for every currency")
    void acceptsTheDecimalsOfEveryCurrency() {
        CURRENCIES.forEach(currency -> insertAccount(
                UUID.randomUUID(), amountWithDecimals(allowedDecimals(currency)), currency.getCurrencyCode()));

        assertThatCode(() -> flywayUpTo("latest").migrate()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("One decimal more than its currency allows is found, for every currency the column can exceed")
    void findsOneDecimalTooManyForEveryCurrency() {
        List<Currency> exceedable = CURRENCIES.stream()
                .filter(currency -> allowedDecimals(currency) < COLUMN_DECIMALS)
                .toList();
        exceedable.forEach(currency -> insertAccount(
                UUID.randomUUID(), amountWithDecimals(allowedDecimals(currency) + 1), currency.getCurrencyCode()));
        int applied = appliedMigrations();

        assertThatThrownBy(() -> flywayUpTo("latest").migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(refusal(exceedable.size()));
        assertThat(appliedMigrations()).isEqualTo(applied);
    }

    @ParameterizedTest
    @MethodSource("storedAmounts")
    @DisplayName("The refusal names one amount found, wherever it is stored, and says what to do")
    void namesAnAmountItFound(String kind, Function<LedgerAmountMigrationTest, UUID> store) {
        UUID id = store.apply(this);

        assertThatThrownBy(() -> flywayUpTo("latest").migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(refusal(1) + ", for example " + kind + " " + id + ": 1.0050 EUR. No migration"
                        + " rewrites money: correct these amounts, then upgrade again");
    }
}
