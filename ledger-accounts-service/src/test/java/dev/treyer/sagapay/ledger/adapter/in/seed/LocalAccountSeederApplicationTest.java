package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("local")
class LocalAccountSeederApplicationTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-c000-000000000001");
    private static final UUID CAROL = UUID.fromString("00000000-0000-4000-c000-000000000003");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-c000-000000000002");

    private static Map<String, Object> identity(UUID id, String handle, String currency, String openingBalance) {
        return Map.of(
                "id",
                id.toString(),
                "handle",
                handle,
                "displayName",
                "Name of " + handle,
                "currency",
                currency,
                "openingBalance",
                openingBalance,
                "login",
                true);
    }

    @DynamicPropertySource
    static void manifest(DynamicPropertyRegistry registry) throws IOException {
        Path file = Files.createTempFile("seed-manifest", ".json");
        file.toFile().deleteOnExit();
        Files.writeString(
                file,
                JsonMapper.builder()
                        .build()
                        .writeValueAsString(Map.of(
                                "identities",
                                List.of(
                                        identity(ALICE, "seeded-alice", "EUR", "12.50"),
                                        identity(BOB, "seeded-bob", "USD", "0.00"),
                                        identity(CAROL, "seeded-carol", "GBP", "7.00")))));
        registry.add("ledger.seed.manifest-path", file::toString);
    }

    @Autowired
    private AccountStorePort accounts;

    @Autowired
    private LocalAccountSeeder seeder;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RequestMappingHandlerMapping restMappings;

    @Test
    @DisplayName("A manifest creates its accounts with their ids, currencies and opening balances at startup")
    void aManifestCreatesItsAccountsAtStartup() {
        assertThat(accounts.list(List.of(ALICE, BOB)))
                .extracting(Account::getId, Account::getHandle, Account::getCurrency, Account::getBalance)
                .containsExactlyInAnyOrder(
                        tuple(ALICE, "seeded-alice", "EUR", new BigDecimal("12.5000")),
                        tuple(BOB, "seeded-bob", "USD", new BigDecimal("0.0000")));
    }

    @Test
    @DisplayName("Seeding again creates nothing and leaves the balances as they are")
    void seedingAgainCreatesNothingAndLeavesTheBalances() {
        jdbc.update("UPDATE accounts SET balance = 99 WHERE id = ?", CAROL);
        Integer before = jdbc.queryForObject("SELECT count(*) FROM accounts", Integer.class);

        seeder.run();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Integer.class))
                .isEqualTo(before);
        assertThat(accounts.find(CAROL).orElseThrow().getBalance()).isEqualByComparingTo("99");
    }

    @Test
    @DisplayName("No endpoint creates or credits an account, even under the local profile")
    void noEndpointCreatesOrCreditsAnAccount() {
        assertThat(restMappings.getHandlerMethods().keySet().stream()
                        .map(info -> info.getMethodsCondition().getMethods() + " " + info.getPatternValues())
                        .toList())
                .containsExactlyInAnyOrder(
                        "[GET] [/v1/wallet]",
                        "[GET] [/v1/wallet/postings]",
                        "[GET] [/v1/accounts:lookup]",
                        "[GET] [/v1/accounts:lookupNames]",
                        "[] [/error]",
                        "[] [/error]");
        assertThat(LedgerServiceGrpc.getServiceDescriptor().getMethods())
                .extracting(method -> method.getBareMethodName())
                .containsExactlyInAnyOrder("ReserveFunds", "PostTransfer", "ReleaseReservation", "GetBalance");
    }
}
