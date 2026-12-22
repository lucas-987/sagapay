package dev.treyer.sagapay.common.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Immutable monetary amount. Never a double: money is a fixed-scale BigDecimal
 * plus an ISO-4217 currency. Every construction normalizes the scale and
 * rejects a precision that couldn't be represented without rounding.
 */
public record Money(BigDecimal amount, Currency currency) {

    /** Internal scale, aligned with the ledger's NUMERIC(20,4) column. */
    public static final int SCALE = 4;

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        // RoundingMode.UNNECESSARY: reject silent precision loss instead of rounding it away.
        amount = amount.setScale(SCALE, RoundingMode.UNNECESSARY);
    }

    public static Money newInstance(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public static Money newInstance(BigDecimal amount, String currencyCode) {
        return new Money(amount, Currency.getInstance(currencyCode));
    }

    public String toPlainString() {
        return amount.toPlainString();
    }

    /** For callers holding just a currency code (e.g. an account), not a full {@link Money}. */
    public boolean hasCurrencyCode(String currencyCode) {
        return currency.getCurrencyCode().equals(currencyCode);
    }
}
