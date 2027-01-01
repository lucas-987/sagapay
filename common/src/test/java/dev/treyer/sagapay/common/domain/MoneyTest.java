package dev.treyer.sagapay.common.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Currency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    private static final Money THIRTY_EUROS = new Money(new BigDecimal("30.0000"), Currency.getInstance("EUR"));

    /**
     * The written amounts every contract accepts and refuses, the reference for each service's own
     * copy of {@code Money}.
     */
    @ParameterizedTest(name = "\"{0}\" {1} is accepted: {2}")
    @CsvSource(textBlock = """
            80,                     EUR, true
            80.5,                   EUR, true
            80.05,                  EUR, true
            0,                      EUR, true
            007.50,                 EUR, true
            80.0000,                EUR, true
            80.00000,               EUR, true
            80.001,                 EUR, false
            1.005,                  EUR, false
            9999999999999999,       EUR, true
            9999999999999999.99,    EUR, true
            00000000000000000001,   EUR, true
            10000000000000000,      EUR, false
            80,                     JPY, true
            80.00,                  JPY, true
            80.5,                   JPY, false
            1.005,                  KWD, true
            1.0005,                 KWD, false
            1.0005,                 CLF, true
            1.00005,                CLF, false
            1.0005,                 XAU, true
            1.00005,                XAU, false
            1e3,                    EUR, false
            1E3,                    EUR, false
            +5,                     EUR, false
            -5,                     EUR, false
            ' 5',                   EUR, false
            '5 ',                   EUR, false
            '1 000',                EUR, false
            '',                     EUR, false
            .5,                     EUR, false
            5.,                     EUR, false
            '5,00',                 EUR, false
            1.2.3,                  EUR, false
            ١,                      EUR, false
            abc,                    EUR, false
            80,                     ZZZ, false
            80,                     eur, false
            """)
    void readsExactlyTheAmountsTheContractsAllow(String amount, String currencyCode, boolean accepted) {
        if (accepted) {
            assertThat(Money.newInstance(amount, currencyCode).amount())
                    .isEqualTo(new BigDecimal(amount).setScale(Money.SCALE));
        } else {
            assertThatThrownBy(() -> Money.newInstance(amount, currencyCode))
                    .isExactlyInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest(name = "{0} {1}: {2}")
    @CsvSource(textBlock = """
            1e3,                EUR, 'amount must be digits, optionally followed by a point and digits'
            10000000000000000,  EUR, amount has more than 16 digits before the point
            80.001,             EUR, amount has more decimals than EUR allows
            1.00005,            XAU, amount has more decimals than XAU allows
            80,                 ZZZ, unknown currency code ZZZ
            """)
    void saysWhichRuleAnAmountBreaks(String amount, String currencyCode, String message) {
        assertThatThrownBy(() -> Money.newInstance(amount, currencyCode)).hasMessage(message);
    }

    @Test
    void readsAWrittenAmountAsLongAsItsLimit() {
        assertThat(Money.newInstance(writtenAmountOfLength(64), "EUR")).isEqualTo(Money.newInstance("80", "EUR"));
    }

    @Test
    void refusesAWrittenAmountLongerThanItsLimit() {
        assertThatThrownBy(() -> Money.newInstance(writtenAmountOfLength(65), "EUR"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("amount is longer than 64 characters");
    }

    private static String writtenAmountOfLength(int length) {
        return "0".repeat(length - 2) + "80";
    }

    @ParameterizedTest(name = "{0} {1} is refused")
    @CsvSource({"80.001, EUR", "1E+16, EUR", "-10000000000000000, EUR", "1E+1000000000, EUR", "80.5, JPY"})
    void appliesTheLimitsToAComputedAmountToo(String amount, String currencyCode) {
        assertThatThrownBy(() -> Money.newInstance(new BigDecimal(amount), currencyCode))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "{0} {1} is kept")
    @CsvSource({"-30.0000, EUR", "0E-9, EUR", "80.0000, JPY"})
    void keepsAComputedAmountItsCurrencyCanHold(String amount, String currencyCode) {
        assertThat(Money.newInstance(new BigDecimal(amount), currencyCode).amount())
                .isEqualTo(new BigDecimal(amount).setScale(Money.SCALE));
    }

    @Test
    void isMadeFromAWrittenAmountAndACurrencyCode() {
        assertThat(Money.newInstance("30", "EUR")).isEqualTo(THIRTY_EUROS);
    }

    @Test
    void isMadeFromANumberAndACurrencyCode() {
        assertThat(Money.newInstance(new BigDecimal("30.0"), "EUR")).isEqualTo(THIRTY_EUROS);
    }

    @Test
    void writesItsAmountWithoutExponent() {
        assertThat(Money.newInstance(new BigDecimal("1E+3"), "EUR").toPlainString())
                .isEqualTo("1000.0000");
    }

    @Test
    void tellsWhetherItIsInACurrency() {
        assertThat(THIRTY_EUROS.hasCurrencyCode("EUR")).isTrue();
        assertThat(THIRTY_EUROS.hasCurrencyCode("USD")).isFalse();
    }
}
