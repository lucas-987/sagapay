package dev.treyer.sagapay.ledger.application.service;

import dev.treyer.sagapay.ledger.application.port.in.AccountHandleTakenException;
import dev.treyer.sagapay.ledger.application.port.in.AccountRegistration;
import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.application.port.out.PostingIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.PostingStorePort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The registration and the total balance only reach the account store, so the ports are mocks. */
class LedgerServiceAccountRegistrationTest {

    private static final UUID MARCO = UUID.fromString("00000000-0000-4000-a000-000000000013");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-a000-0000000000ff");

    private final AccountStorePort accounts = mock(AccountStorePort.class);
    private final LedgerService service = new LedgerService(
            accounts,
            mock(ReservationStorePort.class),
            mock(PostingStorePort.class),
            mock(ReservationIdempotencyPort.class),
            mock(PostingIdempotencyPort.class),
            new ReservationSettings(60_000));

    private static Account marco(UUID id, String balance) {
        return new Account(id, "marco", "Marco", "EUR", new BigDecimal(balance));
    }

    @Test
    void anAccountWhoseHandleIsFreeIsRegistered() {
        Account account = marco(MARCO, "150000.00");
        when(accounts.lookupByHandle("marco")).thenReturn(Optional.empty());

        assertThat(service.registerAccount(account)).isEqualTo(AccountRegistration.REGISTERED);
        verify(accounts).register(account);
    }

    @Test
    void anAccountRegisteredUnderTheSameIdIsLeftAsItIs() {
        when(accounts.lookupByHandle("marco")).thenReturn(Optional.of(marco(MARCO, "99")));

        assertThat(service.registerAccount(marco(MARCO, "150000.00")))
                .isEqualTo(AccountRegistration.ALREADY_REGISTERED);
        verify(accounts, never()).register(any());
    }

    @Test
    void aHandleRegisteredUnderAnotherIdIsRefusedWithBothFacts() {
        when(accounts.lookupByHandle("marco")).thenReturn(Optional.of(marco(OTHER, "1")));

        assertThatThrownBy(() -> service.registerAccount(marco(MARCO, "1.00")))
                .isInstanceOfSatisfying(AccountHandleTakenException.class, taken -> {
                    assertThat(taken.getHandle()).isEqualTo("marco");
                    assertThat(taken.getRegisteredId()).isEqualTo(OTHER);
                })
                .hasMessage("the account marco exists with id " + OTHER);
        verify(accounts, never()).register(any());
    }

    @Test
    void theTotalBalanceIsTheStoresSum() {
        when(accounts.computeTotalBalance()).thenReturn(new BigDecimal("1234.5000"));

        assertThat(service.computeTotalBalance()).isEqualTo(new BigDecimal("1234.5000"));
    }
}
