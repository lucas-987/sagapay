package dev.treyer.sagapay.ledger.adapter.out.metrics.micrometer;

import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BalanceMetricsMicrometerAdapterTest {

    private final AccountStorePort accounts = mock(AccountStorePort.class);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void theGaugeReadsTheTotalBalanceOfTheAccountsWhenItIsScraped() {
        when(accounts.computeTotalBalance()).thenReturn(new BigDecimal("1000.2500"), new BigDecimal("990.2500"));
        new BalanceMetricsMicrometerAdapter(registry, accounts);

        double first = registry.get("balance.accounts").gauge().value();
        double second = registry.get("balance.accounts").gauge().value();

        assertThat(first).isEqualTo(1000.25);
        assertThat(second).isEqualTo(990.25);
    }

    @Test
    void theGaugeHasAGapWhenTheAccountsCannotBeRead() {
        when(accounts.computeTotalBalance()).thenThrow(new IllegalStateException("database down"));
        new BalanceMetricsMicrometerAdapter(registry, accounts);

        assertThat(registry.get("balance.accounts").gauge().value()).isNaN();
    }

    @Test
    void theGaugeCarriesNoUnitAndNoTag() {
        new BalanceMetricsMicrometerAdapter(registry, accounts);

        assertThat(registry.get("balance.accounts").gauge().getId().getBaseUnit())
                .isNull();
        assertThat(registry.get("balance.accounts").gauge().getId().getTags()).isEmpty();
    }
}
