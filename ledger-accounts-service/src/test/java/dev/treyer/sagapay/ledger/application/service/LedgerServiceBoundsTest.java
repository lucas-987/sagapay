package dev.treyer.sagapay.ledger.application.service;

import dev.treyer.sagapay.ledger.application.port.in.AccountIdsOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.LimitOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.ListPostingsUseCase;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountNamesUseCase;
import dev.treyer.sagapay.ledger.application.port.out.AccountPort;
import dev.treyer.sagapay.ledger.application.port.out.LedgerIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.PostingPort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationPort;
import dev.treyer.sagapay.ledger.domain.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The bounds are refused before any port is read, so the ports are mocks. */
class LedgerServiceBoundsTest {

    private final AccountPort accounts = mock(AccountPort.class);
    private final PostingPort postings = mock(PostingPort.class);
    private final LedgerService service = new LedgerService(
            accounts,
            mock(ReservationPort.class),
            postings,
            mock(LedgerIdempotencyPort.class),
            new JsonMapper(),
            new ReservationSettings(60_000));

    private static Set<UUID> ids(int count) {
        return Stream.generate(UUID::randomUUID).limit(count).collect(Collectors.toSet());
    }

    @Test
    void lookupNamesRefusesNoId() {
        assertThatThrownBy(() -> service.lookupNames(Set.of()))
                .isInstanceOf(AccountIdsOutOfBoundsException.class)
                .hasMessage("ids must hold between 1 and 50 account ids");
        verifyNoInteractions(accounts);
    }

    @Test
    void lookupNamesRefusesOneIdOverTheBound() {
        Set<UUID> ids = ids(LookupAccountNamesUseCase.LOOKUP_ACCOUNT_NAMES_MAX_IDS + 1);

        assertThatThrownBy(() -> service.lookupNames(ids)).isInstanceOf(AccountIdsOutOfBoundsException.class);
        verifyNoInteractions(accounts);
    }

    @Test
    void lookupNamesReadsExactlyTheBound() {
        Set<UUID> ids = ids(LookupAccountNamesUseCase.LOOKUP_ACCOUNT_NAMES_MAX_IDS);
        when(accounts.findAllById(ids)).thenReturn(List.of());

        assertThat(service.lookupNames(ids)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, ListPostingsUseCase.LIST_POSTINGS_MAX_LIMIT + 1})
    void listPostingsRefusesALimitOutOfBounds(int limit) {
        assertThatThrownBy(() -> service.listPostings(UUID.randomUUID(), null, null, limit))
                .isInstanceOf(LimitOutOfBoundsException.class)
                .hasMessage("limit must be between 1 and 500, was " + limit);
        verifyNoInteractions(accounts, postings);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, ListPostingsUseCase.LIST_POSTINGS_MAX_LIMIT})
    void listPostingsReadsOneRowMoreThanALimitWithinBounds(int limit) {
        Account account = new Account("bounds", "Bounds", "EUR", BigDecimal.ZERO);
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));

        assertThat(service.listPostings(account.getId(), null, null, limit).items())
                .isEmpty();
        verify(postings).findPage(account.getId(), null, null, limit + 1);
    }
}
