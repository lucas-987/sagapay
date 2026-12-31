package dev.treyer.sagapay.common.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable monetary amount. Never a double: money is a fixed-scale BigDecimal
 * plus an ISO-4217 currency. Every construction normalizes the scale and
 * refuses, with an {@link IllegalArgumentException}, an amount the ledger cannot
 * hold or the currency cannot express.
 */
public record Money(BigDecimal amount, Currency currency) {

    /** Internal scale, aligned with the ledger's NUMERIC(20,4) column. */
    public static final int SCALE = 4;

    /**
     * The longest written amount that is read: well past the digits the column holds, for the leading and
     * trailing zeros the rules allow, and short enough that parsing it costs nothing.
     */
    public static final int MAX_WRITTEN_LENGTH = 64;

    /** What the precision of that column leaves before the point. */
    private static final int MAX_INTEGER_DIGITS = 16;

    // No sign: no amount a contract carries has a meaning when negative.
    private static final Pattern WRITTEN_AMOUNT = Pattern.compile("\\d+(\\.\\d+)?");

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        // Trailing zeros are not significant: 80.0000 is a valid amount of euros.
        BigDecimal significant = amount.stripTrailingZeros();
        if (significant.precision() - significant.scale() > MAX_INTEGER_DIGITS) {
            throw new IllegalArgumentException(
                    "amount has more than " + MAX_INTEGER_DIGITS + " digits before the point");
        }
        if (significant.scale() > computeAllowedDecimals(currency)) {
            throw new IllegalArgumentException(
                    "amount has more decimals than " + currency.getCurrencyCode() + " allows");
        }
        amount = amount.setScale(SCALE, RoundingMode.UNNECESSARY);
    }

    /** Reads an amount as a contract writes it. */
    public static Money newInstance(String amount, String currencyCode) {
        // Checked first: the time BigDecimal takes to parse grows faster than the text.
        if (amount.length() > MAX_WRITTEN_LENGTH) {
            throw new IllegalArgumentException("amount is longer than " + MAX_WRITTEN_LENGTH + " characters");
        }
        if (!WRITTEN_AMOUNT.matcher(amount).matches()) {
            throw new IllegalArgumentException("amount must be digits, optionally followed by a point and digits");
        }
        return new Money(new BigDecimal(amount), getCurrency(currencyCode));
    }

    public static Money newInstance(BigDecimal amount, String currencyCode) {
        return new Money(amount, getCurrency(currencyCode));
    }

    public String toPlainString() {
        return amount.toPlainString();
    }

    /** For callers holding just a currency code (e.g. an account), not a full {@link Money}. */
    public boolean hasCurrencyCode(String currencyCode) {
        return currency.getCurrencyCode().equals(currencyCode);
    }

    private static Currency getCurrency(String currencyCode) {
        try {
            return Currency.getInstance(currencyCode);
        } catch (IllegalArgumentException e) {
            // The JDK gives its refusal no message.
            throw new IllegalArgumentException("unknown currency code " + currencyCode, e);
        }
    }

    private static int computeAllowedDecimals(Currency currency) {
        int minorUnit = currency.getDefaultFractionDigits();
        // ISO 4217 gives some codes, such as gold, no minor unit: only the storage limit applies.
        return minorUnit < 0 ? SCALE : minorUnit;
    }
}
