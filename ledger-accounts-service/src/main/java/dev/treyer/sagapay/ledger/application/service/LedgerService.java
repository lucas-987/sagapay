package dev.treyer.sagapay.ledger.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.application.LogFields;
import dev.treyer.sagapay.ledger.application.port.in.AccountHandleTakenException;
import dev.treyer.sagapay.ledger.application.port.in.AccountIdsOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.application.port.in.AccountRegistration;
import dev.treyer.sagapay.ledger.application.port.in.ComputeTotalBalanceQuery;
import dev.treyer.sagapay.ledger.application.port.in.ExpireOverdueReservationsUseCase;
import dev.treyer.sagapay.ledger.application.port.in.GetBalanceQuery;
import dev.treyer.sagapay.ledger.application.port.in.GetWalletQuery;
import dev.treyer.sagapay.ledger.application.port.in.HandleUnknownException;
import dev.treyer.sagapay.ledger.application.port.in.ListPostingsQuery;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountNamesQuery;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountQuery;
import dev.treyer.sagapay.ledger.application.port.in.PostTransferUseCase;
import dev.treyer.sagapay.ledger.application.port.in.PostingPageSizeOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.RegisterAccountUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ReleaseReservationUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ReserveFundsUseCase;
import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.application.port.out.PostingIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.PostingStorePort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.domain.AccountLookup;
import dev.treyer.sagapay.ledger.domain.AmountNotPositiveException;
import dev.treyer.sagapay.ledger.domain.Posting;
import dev.treyer.sagapay.ledger.domain.PostingCursor;
import dev.treyer.sagapay.ledger.domain.PostingIdempotencyRecord;
import dev.treyer.sagapay.ledger.domain.PostingLeg;
import dev.treyer.sagapay.ledger.domain.PostingPage;
import dev.treyer.sagapay.ledger.domain.Reservation;
import dev.treyer.sagapay.ledger.domain.ReservationIdempotencyRecord;
import dev.treyer.sagapay.ledger.domain.ReservationNotMatchedException;
import dev.treyer.sagapay.ledger.domain.ReservationResult;
import dev.treyer.sagapay.ledger.domain.TransferIdempotencyConflictException;
import dev.treyer.sagapay.ledger.domain.TransferRequest;
import dev.treyer.sagapay.ledger.domain.WalletSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static net.logstash.logback.argument.StructuredArguments.kv;

@Service
public class LedgerService
        implements ReserveFundsUseCase,
                PostTransferUseCase,
                ReleaseReservationUseCase,
                GetBalanceQuery,
                GetWalletQuery,
                ListPostingsQuery,
                LookupAccountQuery,
                LookupAccountNamesQuery,
                ExpireOverdueReservationsUseCase,
                RegisterAccountUseCase,
                ComputeTotalBalanceQuery {

    private static final Logger log = LoggerFactory.getLogger(LedgerService.class);

    private final AccountStorePort accountStore;
    private final ReservationStorePort reservationStore;
    private final PostingStorePort postingStore;
    private final ReservationIdempotencyPort reservationIdempotency;
    private final PostingIdempotencyPort postingIdempotency;
    private final long reservationTtlMs;

    public LedgerService(
            AccountStorePort accountStore,
            ReservationStorePort reservationStore,
            PostingStorePort postingStore,
            ReservationIdempotencyPort reservationIdempotency,
            PostingIdempotencyPort postingIdempotency,
            ReservationSettings reservationSettings) {
        this.accountStore = accountStore;
        this.reservationStore = reservationStore;
        this.postingStore = postingStore;
        this.reservationIdempotency = reservationIdempotency;
        this.postingIdempotency = postingIdempotency;
        this.reservationTtlMs = reservationSettings.ttlMs();
    }

    @Override
    @Transactional
    public ReservationResult reserveFunds(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
        // The lock serializes replays of the same transferId, so the result can be
        // computed before the idempotent write.
        Account account = accountStore
                .findForTransfer(fromAccountId)
                .orElseThrow(() -> new AccountNotFoundException(fromAccountId));
        // Refused here rather than at the post: no hold is placed for a transfer that cannot
        // be posted, and the sender learns of it before the fraud check.
        Account toAccount = accountStore.find(toAccountId).orElseThrow(() -> new AccountNotFoundException(toAccountId));

        account.requireSameCurrency(amount);
        toAccount.requireSameCurrency(amount);
        BigDecimal requestedAmount = amount.amount();
        if (requestedAmount.signum() <= 0) {
            // A non-positive amount would pass the funds check and only fail on the
            // table's CHECK constraint, as a 500.
            throw new AmountNotPositiveException(requestedAmount);
        }

        BigDecimal held = reservationStore.computeHeldAmount(fromAccountId);
        BigDecimal available = account.computeAvailableBalance(held);

        UUID reservationId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusMillis(reservationTtlMs);
        ReservationResult result = available.compareTo(requestedAmount) >= 0
                ? new ReservationResult.Ok(reservationId, expiresAt)
                : new ReservationResult.InsufficientFunds();

        TransferRequest request = new TransferRequest(fromAccountId, toAccountId, requestedAmount);
        boolean recorded =
                reservationIdempotency.tryRegister(new ReservationIdempotencyRecord(transferId, request, result));
        if (!recorded) {
            // Safety net behind the lock: a concurrent replay recorded its result
            // first. Return it only if it was the same call.
            ReservationIdempotencyRecord previous = reservationIdempotency
                    .findReservationRecordOfTransfer(transferId)
                    .orElseThrow(() -> new IllegalStateException("idempotency row vanished for " + transferId));
            if (!previous.isSameRequest(request)) {
                log.warn("reservation replayed with other parameters", kv(LogFields.TRANSFER_ID, transferId));
                throw new TransferIdempotencyConflictException(transferId, fromAccountId, toAccountId, requestedAmount);
            }
            return previous.result();
        }

        if (result instanceof ReservationResult.Ok) {
            reservationStore.reserve(
                    new Reservation(reservationId, fromAccountId, toAccountId, transferId, requestedAmount, expiresAt));
            // As text: an Instant argument makes the log encoder of the deployed service fail on
            // the whole line, which is then written nowhere.
            log.info(
                    "funds reserved",
                    kv(LogFields.TRANSFER_ID, transferId),
                    kv(LogFields.RESERVATION_ID, reservationId),
                    kv(LogFields.RESERVATION_EXPIRES_AT, expiresAt.toString()));
        } else {
            log.info("reservation refused, insufficient funds", kv(LogFields.TRANSFER_ID, transferId));
        }
        return result;
    }

    // Idempotence is checked before mutating, unlike reserveFunds: here computing
    // the result is the mutation itself.
    @Override
    @Transactional
    public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
        BigDecimal requestedAmount = amount.amount();
        TransferRequest request = new TransferRequest(fromAccountId, toAccountId, requestedAmount);
        if (findPostingRequiringSameRequest(transferId, request).isPresent()) {
            return;
        }

        // Locks taken in ascending id order, so two opposite transfers cannot
        // deadlock.
        Account fromAccount = null;
        Account toAccount = null;
        for (UUID id : Stream.of(fromAccountId, toAccountId).sorted().toList()) {
            Account locked = accountStore.findForTransfer(id).orElseThrow(() -> new AccountNotFoundException(id));
            if (id.equals(fromAccountId)) {
                fromAccount = locked;
            }
            if (id.equals(toAccountId)) {
                toAccount = locked;
            }
        }

        fromAccount.requireSameCurrency(amount);
        toAccount.requireSameCurrency(amount);

        // A concurrent replay may have committed since the lock-free check.
        if (findPostingRequiringSameRequest(transferId, request).isPresent()) {
            return;
        }

        if (!reservationStore.tryPost(transferId, fromAccountId, toAccountId, requestedAmount)) {
            log.warn("post refused, no matching reservation", kv(LogFields.TRANSFER_ID, transferId));
            throw new ReservationNotMatchedException(transferId, fromAccountId, toAccountId, requestedAmount);
        }

        if (!accountStore.tryPostDebit(fromAccountId, requestedAmount)) {
            // The reservation guaranteed the funds. Failing the transaction also
            // undoes the reservation consumption above.
            throw new IllegalStateException("reservation consumed but debit failed for transferId " + transferId
                    + " on account " + fromAccountId);
        }
        accountStore.postCredit(toAccountId, requestedAmount);
        UUID entryGroup = UUID.randomUUID();
        postingStore.post(new Posting(entryGroup, fromAccountId, transferId, PostingLeg.DEBIT, requestedAmount));
        postingStore.post(new Posting(entryGroup, toAccountId, transferId, PostingLeg.CREDIT, requestedAmount));
        postingIdempotency.tryRegister(new PostingIdempotencyRecord(transferId, request));
        log.info(
                "transfer posted",
                kv(LogFields.TRANSFER_ID, transferId),
                kv(LogFields.POSTING_ENTRY_GROUP, entryGroup));
    }

    @Override
    @Transactional
    public void releaseReservation(String transferId, UUID reservationId) {
        if (reservationStore.tryRelease(transferId, reservationId)) {
            log.info(
                    "reservation released",
                    kv(LogFields.TRANSFER_ID, transferId),
                    kv(LogFields.RESERVATION_ID, reservationId));
        }
    }

    @Override
    @Transactional
    public int expireOverdueReservations() {
        return reservationStore.expireOverdue();
    }

    @Override
    @Transactional(readOnly = true)
    public Money getBalance(UUID accountId) {
        Account account = requireAccount(accountId);
        return Money.newInstance(account.getBalance(), account.getCurrency());
    }

    // One snapshot for both reads, with no lock: under read committed, a credit and a hold committed
    // between them would give a negative available amount.
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WalletSnapshot getWallet(UUID accountId) {
        Account account = requireAccount(accountId);
        BigDecimal held = reservationStore.computeHeldAmount(accountId);
        BigDecimal available = account.computeAvailableBalance(held);
        String currency = account.getCurrency();
        return new WalletSnapshot(
                Money.newInstance(account.getBalance(), currency),
                Money.newInstance(available, currency),
                Money.newInstance(held, currency));
    }

    // Fetches limit + 1 rows: the extra one only signals a next page.
    @Override
    @Transactional(readOnly = true)
    public PostingPage listPostings(UUID accountId, Instant from, PostingCursor after, int limit) {
        if (limit < 1 || limit > LIST_POSTINGS_MAX_LIMIT) {
            throw new PostingPageSizeOutOfBoundsException(limit, LIST_POSTINGS_MAX_LIMIT);
        }
        Account account = requireAccount(accountId);
        List<Posting> rows = postingStore.listPage(accountId, from, after, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<Posting> items = hasMore ? rows.subList(0, limit) : rows;
        PostingCursor next = hasMore ? PostingCursor.fromPosting(items.get(items.size() - 1)) : null;
        return new PostingPage(items, account.getCurrency(), next);
    }

    // Never exposes the balance: this answers "who is this" before sending money.
    @Override
    @Transactional(readOnly = true)
    public AccountLookup lookupAccount(String handle) {
        Account account = accountStore.lookupByHandle(handle).orElseThrow(() -> new HandleUnknownException(handle));
        return new AccountLookup(account.getId(), account.getDisplayName());
    }

    @Override
    @Transactional
    public AccountRegistration registerAccount(Account account) {
        Optional<Account> registered = accountStore.lookupByHandle(account.getHandle());
        if (registered.isEmpty()) {
            accountStore.register(account);
            return AccountRegistration.REGISTERED;
        }
        UUID registeredId = registered.get().getId();
        if (!registeredId.equals(account.getId())) {
            throw new AccountHandleTakenException(account.getHandle(), registeredId);
        }
        return AccountRegistration.ALREADY_REGISTERED;
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal computeTotalBalance() {
        return accountStore.computeTotalBalance();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AccountLookup> lookupAccountNames(Set<UUID> accountIds) {
        if (accountIds.isEmpty() || accountIds.size() > LOOKUP_ACCOUNT_NAMES_MAX_IDS) {
            throw new AccountIdsOutOfBoundsException();
        }
        return accountStore.list(accountIds).stream()
                .map(account -> new AccountLookup(account.getId(), account.getDisplayName()))
                .toList();
    }

    private Account requireAccount(UUID accountId) {
        return accountStore.find(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    private Optional<PostingIdempotencyRecord> findPostingRequiringSameRequest(
            String transferId, TransferRequest request) {
        Optional<PostingIdempotencyRecord> posted = postingIdempotency.findPostingRecordOfTransfer(transferId);
        if (posted.isPresent() && !posted.get().isSameRequest(request)) {
            log.warn("post replayed with other parameters", kv(LogFields.TRANSFER_ID, transferId));
            throw new TransferIdempotencyConflictException(
                    transferId, request.fromAccountId(), request.toAccountId(), request.amount());
        }
        return posted;
    }
}
