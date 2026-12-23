package dev.treyer.sagapay.ledger.domain;

import dev.treyer.sagapay.common.domain.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountTest {

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    private static Account accountOf(String currency, String balance) {
        return new Account(ACCOUNT_ID, "alice", "Alice", currency, new BigDecimal(balance));
    }

    @ParameterizedTest
    @CsvSource({
        // balance, held, available
        "100.0000, 0, 100.0000",
        "100.0000, 0.0000, 100.0000",
        "100.0000, 0.00, 100.0000",
        "100.00, 0.0000, 100.0000",
        "100.0000, 30.2500, 69.7500",
        "100.0000, 99.9999, 0.0001",
        "100.0000, 100.0000, 0.0000",
        "100, 100, 0",
        "0.0000, 0.0000, 0.0000",
        "100.0000, 100.0001, -0.0001",
        "100.0000, 250.0000, -150.0000",
    })
    void theAvailableBalanceIsTheBalanceLessTheHeldAmount(String balance, String held, String available) {
        BigDecimal result = accountOf("EUR", balance).computeAvailableBalance(new BigDecimal(held));

        assertThat(result).isEqualTo(new BigDecimal(available));
    }

    @Test
    void theAvailableBalanceOfAnAccountWithNoHeldAmountIsItsBalanceAtTheScaleOfTheBalance() {
        BigDecimal result = accountOf("EUR", "12.5000").computeAvailableBalance(BigDecimal.ZERO);

        assertThat(result).isEqualTo(new BigDecimal("12.5000"));
        assertThat(result.scale()).isEqualTo(4);
    }

    @Test
    void anAmountInTheCurrencyOfTheAccountPasses() {
        Account account = accountOf("EUR", "100.0000");

        assertThatCode(() -> account.requireSameCurrency(Money.newInstance("5.0000", "EUR")))
                .doesNotThrowAnyException();
    }

    @Test
    void anAmountInAnotherCurrencyIsRefusedWithTheAccountAndBothCurrencies() {
        Account account = accountOf("EUR", "100.0000");

        assertThatThrownBy(() -> account.requireSameCurrency(Money.newInstance("5.0000", "USD")))
                .isExactlyInstanceOf(CurrencyMismatchException.class)
                .hasMessage("currency mismatch: account 00000000-0000-0000-0000-00000000000a is EUR, amount is USD");
    }

    @Test
    void theCurrencyCodeOfTheAccountIsComparedCaseSensitively() {
        Account account = accountOf("eur", "100.0000");

        assertThatThrownBy(() -> account.requireSameCurrency(Money.newInstance("5.0000", "EUR")))
                .isExactlyInstanceOf(CurrencyMismatchException.class)
                .hasMessage("currency mismatch: account 00000000-0000-0000-0000-00000000000a is eur, amount is EUR");
    }
}
