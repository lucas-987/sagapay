package dev.treyer.sagapay.common.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Currency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    private static final Money THIRTY_EUROS = new Money(new BigDecimal("30.0000"), Currency.getInstance("EUR"));

    @Test
    void isMadeFromAWrittenAmountAndACurrencyCode() {
        assertThat(Money.newInstance("30", "EUR")).isEqualTo(THIRTY_EUROS);
    }

    @Test
    void isMadeFromANumberAndACurrencyCode() {
        assertThat(Money.newInstance(new BigDecimal("30.0"), "EUR")).isEqualTo(THIRTY_EUROS);
    }

    @Test
    void refusesAnAmountItWouldHaveToRound() {
        assertThatThrownBy(() -> Money.newInstance("0.00001", "EUR")).isExactlyInstanceOf(ArithmeticException.class);
    }

    @Test
    void writesItsAmountWithoutExponent() {
        assertThat(Money.newInstance("1E+3", "EUR").toPlainString()).isEqualTo("1000.0000");
    }

    @Test
    void tellsWhetherItIsInACurrency() {
        assertThat(THIRTY_EUROS.hasCurrencyCode("EUR")).isTrue();
        assertThat(THIRTY_EUROS.hasCurrencyCode("USD")).isFalse();
    }
}
