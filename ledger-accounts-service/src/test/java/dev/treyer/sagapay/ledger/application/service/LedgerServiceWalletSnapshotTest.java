package dev.treyer.sagapay.ledger.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.application.port.in.GetWalletQuery;
import dev.treyer.sagapay.ledger.application.port.out.ReservationStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.domain.WalletSnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

/** Against a real Postgres: what a transaction reads is decided by its isolation level. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "spring.grpc.server.port=0")
class LedgerServiceWalletSnapshotTest {

    @Autowired
    private GetWalletQuery getWalletQuery;

    @Autowired
    private AccountJpaRepository accounts;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private ReservationStorePort reservationStore;

    @Test
    @DisplayName("A credit and a hold committed while a wallet is read change none of its amounts")
    void readsTheBalanceAndTheHoldsFromOneSnapshot() {
        UUID account = accounts.save(
                        new Account("test-" + UUID.randomUUID(), "Test User", "EUR", new BigDecimal("10.0000")))
                .getId();
        doAnswer(invocation -> {
                    creditThenHoldFromAnotherTransaction(account);
                    return invocation.callRealMethod();
                })
                .when(reservationStore)
                .computeHeldAmount(account);

        WalletSnapshot wallet = getWalletQuery.getWallet(account);

        assertThat(wallet)
                .isEqualTo(new WalletSnapshot(
                        Money.newInstance("10.00", "EUR"),
                        Money.newInstance("10.00", "EUR"),
                        Money.newInstance("0", "EUR")));
    }

    // Another thread has its own connection, outside the transaction of the wallet's read.
    private void creditThenHoldFromAnotherTransaction(UUID account) {
        CompletableFuture.runAsync(() -> {
                    jdbcTemplate.update("update accounts set balance = balance + 10 where id = ?", account);
                    jdbcTemplate.update(
                            "insert into reservations (account_id, to_account_id, transfer_id, amount, expires_at)"
                                    + " values (?, gen_random_uuid(), 'concurrent', 20, now() + interval '1 hour')",
                            account);
                })
                .join();
    }
}
