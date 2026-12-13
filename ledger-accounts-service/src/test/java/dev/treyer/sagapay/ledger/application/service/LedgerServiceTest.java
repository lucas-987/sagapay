package dev.treyer.sagapay.ledger.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.PostingJpaRepository;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.ReservationJpaRepository;
import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.application.port.in.ExpireReservationsUseCase;
import dev.treyer.sagapay.ledger.application.port.in.GetBalanceUseCase;
import dev.treyer.sagapay.ledger.application.port.in.GetWalletUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ListPostingsUseCase;
import dev.treyer.sagapay.ledger.application.port.in.PostTransferUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ReleaseReservationUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ReserveFundsUseCase;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.domain.CurrencyMismatchException;
import dev.treyer.sagapay.ledger.domain.IdempotencyConflictException;
import dev.treyer.sagapay.ledger.domain.InvalidAmountException;
import dev.treyer.sagapay.ledger.domain.NoMatchingReservationException;
import dev.treyer.sagapay.ledger.domain.Posting;
import dev.treyer.sagapay.ledger.domain.PostingLeg;
import dev.treyer.sagapay.ledger.domain.Reservation;
import dev.treyer.sagapay.ledger.domain.ReservationResult;
import dev.treyer.sagapay.ledger.domain.ReservationStatus;
import dev.treyer.sagapay.ledger.domain.WalletSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Against a real Postgres: row locks and CHECK constraints cannot be mocked. No
 * test transaction: concurrent threads must see committed state. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "spring.grpc.server.port=0")
@ExtendWith(OutputCaptureExtension.class)
class LedgerServiceTest {

    private static final UUID RECIPIENT = UUID.randomUUID();

    @Autowired
    private ReservationSettings reservationSettings;

    @Autowired
    private ReserveFundsUseCase reserveFundsUseCase;

    @Autowired
    private PostTransferUseCase postTransferUseCase;

    @Autowired
    private ReleaseReservationUseCase releaseReservationUseCase;

    @Autowired
    private GetBalanceUseCase getBalanceUseCase;

    @Autowired
    private GetWalletUseCase getWalletUseCase;

    @Autowired
    private ListPostingsUseCase listPostingsUseCase;

    @Autowired
    private ExpireReservationsUseCase expireReservationsUseCase;

    @Autowired
    private AccountJpaRepository accounts;

    @Autowired
    private PostingJpaRepository postings;

    @Autowired
    private ReservationJpaRepository reservations;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Account newAccount(String currency, String balance) {
        return accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", currency, new BigDecimal(balance)));
    }

    /** A reservation needs a recipient that exists. */
    @BeforeEach
    void theRecipientExists() {
        if (accounts.findById(RECIPIENT).isEmpty()) {
            accounts.save(new Account(RECIPIENT, "test-" + RECIPIENT, "Test Recipient", "EUR", BigDecimal.ZERO));
        }
    }

    @Test
    void reserveFundsRefusesAnUnknownRecipientAndHoldsNothing() {
        Account from = newAccount("EUR", "100.0000");
        UUID unknown = UUID.randomUUID();
        String transferId = UUID.randomUUID().toString();

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        transferId, from.getId(), unknown, Money.newInstance("30.00", "EUR")))
                .isExactlyInstanceOf(AccountNotFoundException.class)
                .hasMessage("unknown account " + unknown);
        assertThat(reservations.findByTransferId(transferId)).isEmpty();
        assertThat(getWalletUseCase.getWallet(from.getId()).available().amount())
                .isEqualByComparingTo("100");
    }

    @Test
    void reserveFundsRefusesAnUnknownSender() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        UUID.randomUUID().toString(), unknown, RECIPIENT, Money.newInstance("30.00", "EUR")))
                .isExactlyInstanceOf(AccountNotFoundException.class)
                .hasMessage("unknown account " + unknown);
    }

    @Test
    void postTransferRefusesAnUnknownRecipient() {
        Account from = newAccount("EUR", "100.0000");
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(
                        UUID.randomUUID().toString(), from.getId(), unknown, Money.newInstance("30.00", "EUR")))
                .isExactlyInstanceOf(AccountNotFoundException.class)
                .hasMessage("unknown account " + unknown);
    }

    @Test
    void getBalanceRefusesAnUnknownAccount() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> getBalanceUseCase.getBalance(unknown))
                .isExactlyInstanceOf(AccountNotFoundException.class)
                .hasMessage("unknown account " + unknown);
    }

    @Test
    void getWalletRefusesAnUnknownAccount() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> getWalletUseCase.getWallet(unknown))
                .isExactlyInstanceOf(AccountNotFoundException.class)
                .hasMessage("unknown account " + unknown);
    }

    @Test
    void listPostingsRefusesAnUnknownAccount() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> listPostingsUseCase.listPostings(unknown, null, null, 10))
                .isExactlyInstanceOf(AccountNotFoundException.class)
                .hasMessage("unknown account " + unknown);
    }

    @Test
    void conservationInvariantHoldsAfterPostTransfer() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount);
        boolean posted = postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount);

        assertThat(posted).isTrue();
        List<Posting> rows = postings.findAll().stream()
                .filter(p -> p.getTransferId().equals(transferId))
                .collect(Collectors.toList());
        BigDecimal signedSum = rows.stream()
                .map(p -> p.getLeg() == PostingLeg.DEBIT ? p.getAmount().negate() : p.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(signedSum).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void concurrentReserveFundsOnlyOneSucceedsWhenFundsCoverJustOne() throws Exception {
        Account account = newAccount("EUR", "100.0000");
        Money amount = Money.newInstance("60.00", "EUR"); // 2 x 60 > 100

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<ReservationResult> attempt = () -> {
                ready.countDown();
                go.await();
                return reserveFundsUseCase.reserveFunds(
                        UUID.randomUUID().toString(), account.getId(), RECIPIENT, amount);
            };
            Future<ReservationResult> f1 = pool.submit(attempt);
            Future<ReservationResult> f2 = pool.submit(attempt);
            ready.await();
            go.countDown();

            List<ReservationResult> results = List.of(f1.get(), f2.get());
            long okCount = results.stream()
                    .filter(r -> r instanceof ReservationResult.Ok)
                    .count();
            long insufficientCount = results.stream()
                    .filter(r -> r instanceof ReservationResult.InsufficientFunds)
                    .count();

            assertThat(okCount).isEqualTo(1);
            assertThat(insufficientCount).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void postTransferIsIdempotentOnSameTransferId() {
        Account from = newAccount("EUR", "50.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("20.00", "EUR");
        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount);

        boolean first = postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount);
        boolean second = postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount);

        assertThat(first).isTrue();
        assertThat(second).isTrue();
        Account reloaded = accounts.findById(from.getId()).orElseThrow();
        assertThat(reloaded.getBalance()).isEqualByComparingTo("30.0000");
    }

    @Test
    void balanceNeverGoesNegativeEvenBypassingApplicationLogic() {
        Account account = newAccount("EUR", "10.0000");

        // Bypasses the application guard to test the CHECK constraint alone.
        assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE accounts SET balance = balance - 100 WHERE id = ?", account.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void reserveFundsRejectsCurrencyMismatch() {
        Account account = newAccount("EUR", "100.0000");
        Money usdAmount = Money.newInstance("10.00", "USD");

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        UUID.randomUUID().toString(), account.getId(), RECIPIENT, usdAmount))
                .isInstanceOf(CurrencyMismatchException.class)
                .hasMessageContaining("currency mismatch");
    }

    @Test
    void reserveFundsRejectsCurrencyMismatchOnSenderAccount() {
        Account from = newAccount("USD", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount))
                .isExactlyInstanceOf(CurrencyMismatchException.class)
                .hasMessage("currency mismatch: account " + from.getId() + " is USD, amount is EUR");
    }

    @Test
    void reserveFundsRejectsCurrencyMismatchOnDestinationAccount() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("USD", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount))
                .isInstanceOf(CurrencyMismatchException.class)
                .hasMessage("currency mismatch: account " + to.getId() + " is USD, amount is EUR");
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM reservations WHERE transfer_id = ?", Long.class, transferId))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM ledger_idempotency WHERE transfer_id = ?", Long.class, transferId))
                .isZero();
    }

    @Test
    void postTransferRejectsCurrencyMismatchOnDestinationAccount() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("USD", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount))
                .isInstanceOf(CurrencyMismatchException.class);
    }

    @Test
    void postTransferRejectsCurrencyMismatchOnSenderAccount() {
        Account from = newAccount("USD", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount))
                .isExactlyInstanceOf(CurrencyMismatchException.class)
                .hasMessage("currency mismatch: account " + from.getId() + " is USD, amount is EUR");
    }

    @Test
    void postTransferWithoutAnyReservationThrows() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount))
                .isInstanceOf(NoMatchingReservationException.class);
        Account reloaded = accounts.findById(from.getId()).orElseThrow();
        assertThat(reloaded.getBalance()).isEqualByComparingTo("100.0000");
    }

    @Test
    void postTransferWithReservationForADifferentAmountThrows() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), Money.newInstance("20.00", "EUR"));

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(
                        transferId, from.getId(), to.getId(), Money.newInstance("30.00", "EUR")))
                .isInstanceOf(NoMatchingReservationException.class);
    }

    @Test
    void aReservationRecordsItsRecipient() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();

        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), Money.newInstance("30.00", "EUR"));

        assertThat(reservations.findByTransferId(transferId).orElseThrow().getToAccountId())
                .isEqualTo(to.getId());
    }

    @Test
    void aPostMatchingTheReservationConsumesIt() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "5.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");
        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount);

        boolean posted = postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount);

        assertThat(posted).isTrue();
        assertThat(reservations.findByTransferId(transferId).orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CONSUMED);
        assertThat(accounts.findById(from.getId()).orElseThrow().getBalance()).isEqualByComparingTo("70.0000");
        assertThat(accounts.findById(to.getId()).orElseThrow().getBalance()).isEqualByComparingTo("35.0000");
    }

    enum Mismatch {
        RECIPIENT,
        SENDER,
        AMOUNT
    }

    @ParameterizedTest(name = "a post with another {0} is refused and spends nothing")
    @EnumSource(Mismatch.class)
    void aPostDifferingFromTheReservationIsRefusedAndSpendsNothing(Mismatch mismatch) {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        Account other = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), Money.newInstance("30.00", "EUR"));
        UUID postedFrom = mismatch == Mismatch.SENDER ? other.getId() : from.getId();
        UUID postedTo = mismatch == Mismatch.RECIPIENT ? other.getId() : to.getId();
        Money postedAmount = Money.newInstance(mismatch == Mismatch.AMOUNT ? "20.00" : "30.00", "EUR");

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(transferId, postedFrom, postedTo, postedAmount))
                .isInstanceOf(NoMatchingReservationException.class)
                .hasMessage("no ACTIVE reservation for transferId " + transferId + " matching account " + postedFrom
                        + ", recipient " + postedTo + " and amount " + postedAmount.amount());

        assertThat(reservations.findByTransferId(transferId).orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.ACTIVE);
        assertThat(postings.findAll().stream().filter(p -> p.getTransferId().equals(transferId)))
                .isEmpty();
        assertThat(accounts.findById(from.getId()).orElseThrow().getBalance()).isEqualByComparingTo("100.0000");
        assertThat(accounts.findById(to.getId()).orElseThrow().getBalance()).isEqualByComparingTo("0.0000");
        assertThat(accounts.findById(other.getId()).orElseThrow().getBalance()).isEqualByComparingTo("100.0000");
    }

    @Test
    void aReplayWithAnotherRecipientIsNotAnsweredAsTheOriginalCall() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        Account other = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");
        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount);

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(transferId, from.getId(), other.getId(), amount))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessage("transferId " + transferId + " already used with different parameters than account "
                        + from.getId() + " / recipient " + other.getId() + " / amount " + amount.amount());

        assertThat(reservations.findByTransferId(transferId).orElseThrow().getToAccountId())
                .isEqualTo(to.getId());
    }

    @Test
    void reserveFundsReplayWithDifferentAccountThrowsIdempotencyConflict() {
        Account account = newAccount("EUR", "100.0000");
        Account otherAccount = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");
        reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(transferId, otherAccount.getId(), RECIPIENT, amount))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    /** A row stored before the recipient was recorded has no recipient to compare. */
    @Test
    void reserveFundsReplayOfARowWithoutRecipientThrowsIdempotencyConflict() {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "INSERT INTO ledger_idempotency (transfer_id, operation, result_json) VALUES (?, 'RESERVE', ?)",
                transferId,
                "{\"status\":\"INSUFFICIENT_FUNDS\",\"fromAccountId\":\"" + account.getId() + "\",\"amount\":30.00}");

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        transferId, account.getId(), RECIPIENT, Money.newInstance("30.00", "EUR")))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void reserveFundsReplayWithDifferentAmountThrowsIdempotencyConflict() {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, Money.newInstance("30.00", "EUR"));

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        transferId, account.getId(), RECIPIENT, Money.newInstance("31.00", "EUR")))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    /** Expiry is forced in the database: nothing in the application ages a
     * reservation. */
    @Test
    void expiredReservationIsExcludedFromHeldAmount() {
        Account account = newAccount("EUR", "200.0000");
        String transferId = UUID.randomUUID().toString();
        reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, Money.newInstance("50.00", "EUR"));
        jdbcTemplate.update(
                "UPDATE reservations SET expires_at = now() - interval '1 minute' WHERE transfer_id = ?", transferId);

        WalletSnapshot wallet = getWalletUseCase.getWallet(account.getId());

        assertThat(wallet.held().amount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(wallet.available().amount())
                .isEqualByComparingTo(wallet.balance().amount());
    }

    @Test
    void releaseReservationFreesUpTheHold() {
        Account account = newAccount("EUR", "100.0000");
        Money amount = Money.newInstance("40.00", "EUR");
        String transferId = UUID.randomUUID().toString();
        ReservationResult result = reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);
        assertThat(result).isInstanceOf(ReservationResult.Ok.class);
        UUID reservationId = ((ReservationResult.Ok) result).reservationId();

        releaseReservationUseCase.releaseReservation(transferId, reservationId);

        WalletSnapshot wallet = getWalletUseCase.getWallet(account.getId());
        assertThat(wallet.held().amount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(wallet.available().amount())
                .isEqualByComparingTo(wallet.balance().amount());
    }

    @Test
    void releaseReservationSecondCallIsANoop() {
        Account account = newAccount("EUR", "100.0000");
        Money amount = Money.newInstance("40.00", "EUR");
        String transferId = UUID.randomUUID().toString();
        ReservationResult result = reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);
        UUID reservationId = ((ReservationResult.Ok) result).reservationId();

        releaseReservationUseCase.releaseReservation(transferId, reservationId);
        releaseReservationUseCase.releaseReservation(transferId, reservationId);
    }

    @Test
    void releaseReservationOnAnAlreadyReleasedReservationChangesNothing() {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        UUID reservationId = reserve(transferId, account, RECIPIENT, "40.00");
        releaseReservationUseCase.releaseReservation(transferId, reservationId);

        assertReleaseChangesNothing(transferId, reservationId, account, ReservationStatus.RELEASED);
    }

    @Test
    void releaseReservationOnAnExpiredReservationChangesNothing() {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        UUID reservationId = reserve(transferId, account, RECIPIENT, "40.00");
        jdbcTemplate.update(
                "UPDATE reservations SET expires_at = now() - interval '1 minute' WHERE transfer_id = ?", transferId);
        expireReservationsUseCase.expireOverdueReservations();

        assertReleaseChangesNothing(transferId, reservationId, account, ReservationStatus.EXPIRED);
    }

    @Test
    void releaseReservationOnAConsumedReservationChangesNothing() {
        Account account = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        UUID reservationId = reserve(transferId, account, to.getId(), "40.00");
        postTransferUseCase.postTransfer(transferId, account.getId(), to.getId(), Money.newInstance("40.00", "EUR"));

        assertReleaseChangesNothing(transferId, reservationId, account, ReservationStatus.CONSUMED);
    }

    private UUID reserve(String transferId, Account account, UUID recipient, String amount) {
        ReservationResult result = reserveFundsUseCase.reserveFunds(
                transferId, account.getId(), recipient, Money.newInstance(amount, "EUR"));
        return ((ReservationResult.Ok) result).reservationId();
    }

    private void assertReleaseChangesNothing(
            String transferId, UUID reservationId, Account account, ReservationStatus expectedStatus) {
        WalletSnapshot before = getWalletUseCase.getWallet(account.getId());
        assertThat(reservations.findByTransferId(transferId).orElseThrow().getStatus())
                .isEqualTo(expectedStatus);

        releaseReservationUseCase.releaseReservation(transferId, reservationId);

        WalletSnapshot after = getWalletUseCase.getWallet(account.getId());
        assertThat(reservations.findByTransferId(transferId).orElseThrow().getStatus())
                .isEqualTo(expectedStatus);
        assertThat(after.balance().amount())
                .isEqualByComparingTo(before.balance().amount());
        assertThat(after.available().amount())
                .isEqualByComparingTo(before.available().amount());
        assertThat(after.held().amount()).isEqualByComparingTo(before.held().amount());
    }

    @Test
    void getWalletAvailableIsBalanceMinusHeld() {
        Account account = newAccount("EUR", "200.0000");
        Money holdAmount = Money.newInstance("50.00", "EUR");
        reserveFundsUseCase.reserveFunds(UUID.randomUUID().toString(), account.getId(), RECIPIENT, holdAmount);

        WalletSnapshot wallet = getWalletUseCase.getWallet(account.getId());

        assertThat(wallet.balance().amount()).isEqualByComparingTo("200.0000");
        assertThat(wallet.held().amount()).isEqualByComparingTo("50.0000");
        assertThat(wallet.available().amount()).isEqualByComparingTo("150.0000");
    }

    @Test
    void aReservationAnswersTheDateItIsStoredWith() {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        Instant before = Instant.now();

        ReservationResult.Ok result = (ReservationResult.Ok) reserveFundsUseCase.reserveFunds(
                transferId, account.getId(), RECIPIENT, Money.newInstance("30.00", "EUR"));

        assertThat(result.expiresAt()).isAfterOrEqualTo(before.plusMillis(reservationSettings.ttlMs()));
        assertThat(reservations.findByTransferId(transferId).orElseThrow().getExpiresAt())
                .isCloseTo(result.expiresAt(), within(1, ChronoUnit.MILLIS));
    }

    @Test
    void aReplayAnswersTheDateOfTheFirstCall() throws Exception {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");
        ReservationResult first = reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);

        Thread.sleep(5);
        ReservationResult second = reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);

        assertThat(((ReservationResult.Ok) second).expiresAt()).isEqualTo(((ReservationResult.Ok) first).expiresAt());
    }

    @Test
    void aReplayWithOtherParametersIsAWarningNamingTheTransfer(CapturedOutput output) {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, Money.newInstance("30.00", "EUR"));

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        transferId, account.getId(), RECIPIENT, Money.newInstance("31.00", "EUR")))
                .isInstanceOf(IdempotencyConflictException.class);

        assertThat(output.getOut())
                .contains("\"level\":\"WARN\"")
                .contains("reservation replayed with other parameters")
                .contains("\"transfer.id\":\"" + transferId + "\"");
    }

    @Test
    void aPostWithoutItsReservationIsAWarningNamingTheTransfer(CapturedOutput output) {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(
                        transferId, from.getId(), to.getId(), Money.newInstance("10.00", "EUR")))
                .isInstanceOf(NoMatchingReservationException.class);

        assertThat(output.getOut())
                .contains("post refused, no matching reservation")
                .contains("\"transfer.id\":\"" + transferId + "\"");
    }

    @Test
    void reserveFundsIsIdempotentOnSameTransferId() {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        ReservationResult first = reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);
        ReservationResult second = reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);

        assertThat(first).isInstanceOf(ReservationResult.Ok.class);
        assertThat(second).isInstanceOf(ReservationResult.Ok.class);
        assertThat(((ReservationResult.Ok) second).reservationId())
                .isEqualTo(((ReservationResult.Ok) first).reservationId());
        // Throws if the replay created a second reservation.
        assertThat(reservations.findByTransferId(transferId)).isPresent();
    }

    /** The row lock serializes the two calls in practice; what matters is that both
     * return the same result. */
    @Test
    void reserveFundsConcurrentCallsWithSameTransferIdConverge() throws Exception {
        Account account = newAccount("EUR", "100.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("30.00", "EUR");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<ReservationResult> attempt = () -> {
                ready.countDown();
                go.await();
                return reserveFundsUseCase.reserveFunds(transferId, account.getId(), RECIPIENT, amount);
            };
            Future<ReservationResult> f1 = pool.submit(attempt);
            Future<ReservationResult> f2 = pool.submit(attempt);
            ready.await();
            go.countDown();

            ReservationResult r1 = f1.get();
            ReservationResult r2 = f2.get();

            assertThat(r1).isInstanceOf(ReservationResult.Ok.class);
            assertThat(((ReservationResult.Ok) r1).reservationId())
                    .isEqualTo(((ReservationResult.Ok) r2).reservationId());
            assertThat(reservations.findByTransferId(transferId)).isPresent();
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void postTransferReplayWithDifferentDestinationThrowsIdempotencyConflict() {
        Account from = newAccount("EUR", "100.0000");
        Account to = newAccount("EUR", "0.0000");
        Account otherTo = newAccount("EUR", "0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newInstance("20.00", "EUR");
        reserveFundsUseCase.reserveFunds(transferId, from.getId(), to.getId(), amount);
        postTransferUseCase.postTransfer(transferId, from.getId(), to.getId(), amount);

        assertThatThrownBy(() -> postTransferUseCase.postTransfer(transferId, from.getId(), otherTo.getId(), amount))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void reserveFundsRejectsNonPositiveAmount() {
        Account account = newAccount("EUR", "100.0000");

        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        UUID.randomUUID().toString(), account.getId(), RECIPIENT, Money.newInstance("0.00", "EUR")))
                .isInstanceOf(InvalidAmountException.class);
        assertThatThrownBy(() -> reserveFundsUseCase.reserveFunds(
                        UUID.randomUUID().toString(), account.getId(), RECIPIENT, Money.newInstance("-10.00", "EUR")))
                .isInstanceOf(InvalidAmountException.class);
    }

    @Test
    void expireOverdueReservationsTransitionsOnlyExpiredActiveOnes() {
        Account account = newAccount("EUR", "200.0000");
        String expiredTransferId = UUID.randomUUID().toString();
        String freshTransferId = UUID.randomUUID().toString();
        reserveFundsUseCase.reserveFunds(
                expiredTransferId, account.getId(), RECIPIENT, Money.newInstance("30.00", "EUR"));
        reserveFundsUseCase.reserveFunds(
                freshTransferId, account.getId(), RECIPIENT, Money.newInstance("20.00", "EUR"));
        jdbcTemplate.update(
                "UPDATE reservations SET expires_at = now() - interval '1 minute' WHERE transfer_id = ?",
                expiredTransferId);

        int expiredCount = expireReservationsUseCase.expireOverdueReservations();

        // At least one: the sweep is global and may also expire other tests' rows.
        assertThat(expiredCount).isGreaterThanOrEqualTo(1);
        Reservation expired = reservations.findByTransferId(expiredTransferId).orElseThrow();
        Reservation fresh = reservations.findByTransferId(freshTransferId).orElseThrow();
        assertThat(expired.getStatus()).isEqualTo(ReservationStatus.EXPIRED);
        assertThat(fresh.getStatus()).isEqualTo(ReservationStatus.ACTIVE);
    }
}
