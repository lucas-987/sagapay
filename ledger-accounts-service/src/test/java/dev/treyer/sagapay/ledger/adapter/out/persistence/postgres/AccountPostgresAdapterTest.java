package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AccountPostgresAdapterTest {

    private final AccountJpaRepository repository = mock(AccountJpaRepository.class);

    @Test
    void theTotalBalanceIsTheSumOfTheBalancesOfTheRepository() {
        when(repository.sumBalances()).thenReturn(new BigDecimal("30.7500"));

        assertThat(new AccountPostgresAdapter(repository).computeTotalBalance()).isEqualTo(new BigDecimal("30.7500"));
    }
}
