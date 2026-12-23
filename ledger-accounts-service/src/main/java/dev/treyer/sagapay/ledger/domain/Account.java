package dev.treyer.sagapay.ledger.domain;

import dev.treyer.sagapay.common.domain.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "handle", nullable = false, unique = true, length = 64)
    private String handle;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "balance", nullable = false, precision = 20, scale = 4)
    private BigDecimal balance;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Account() {}

    public Account(String handle, String displayName, String currency, BigDecimal balance) {
        this(UUID.randomUUID(), handle, displayName, currency, balance);
    }

    /** For an account whose id is fixed from outside, such as a seeded one matched to an identity. */
    public Account(UUID id, String handle, String displayName, String currency, BigDecimal balance) {
        this.id = Objects.requireNonNull(id, "id");
        this.handle = Objects.requireNonNull(handle, "handle");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.currency = Objects.requireNonNull(currency, "currency");
        this.balance = Objects.requireNonNull(balance, "balance");
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getHandle() {
        return handle;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getBalance() {
        return balance;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** What is left to spend once the amount held by active reservations is set aside. */
    public BigDecimal computeAvailableBalance(BigDecimal held) {
        return balance.subtract(held);
    }

    /** Refuses an amount that is not in the currency of this account: v0.1 converts nothing. */
    public void requireSameCurrency(Money amount) {
        if (!amount.hasCurrencyCode(currency)) {
            throw new CurrencyMismatchException("currency mismatch: account " + id + " is " + currency + ", amount is "
                    + amount.currency().getCurrencyCode());
        }
    }

    // No setBalance(): the balance only changes through the conditional update that
    // guards against overdraft.
}
