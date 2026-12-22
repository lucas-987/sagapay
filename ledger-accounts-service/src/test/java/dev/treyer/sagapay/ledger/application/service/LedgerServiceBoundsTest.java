package dev.treyer.sagapay.ledger.application.service;

import dev.treyer.sagapay.ledger.application.port.in.AccountIdsOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.ListPostingsQuery;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountNamesQuery;
import dev.treyer.sagapay.ledger.application.port.in.PostingPageSizeOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.application.port.out.PostingIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.PostingStorePort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    private final AccountStorePort accounts = mock(AccountStorePort.class);
    private final PostingStorePort postings = mock(PostingStorePort.class);
    private final LedgerService service = new LedgerService(
            accounts,
            mock(ReservationStorePort.class),
            postings,
            mock(ReservationIdempotencyPort.class),
            mock(PostingIdempotencyPort.class),
            new ReservationSettings(60_000));

    private static Set<UUID> ids(int count) {
        return Stream.generate(UUID::randomUUID).limit(count).collect(Collectors.toSet());
    }

    @Test
    void lookupAccountNamesRefusesNoId() {
        assertThatThrownBy(() -> service.lookupAccountNames(Set.of()))
                .isInstanceOf(AccountIdsOutOfBoundsException.class)
                .hasMessage("ids must hold between 1 and 50 account ids");
        verifyNoInteractions(accounts);
    }

    @Test
    void lookupAccountNamesRefusesOneIdOverTheBound() {
        Set<UUID> ids = ids(LookupAccountNamesQuery.LOOKUP_ACCOUNT_NAMES_MAX_IDS + 1);

        assertThatThrownBy(() -> service.lookupAccountNames(ids)).isInstanceOf(AccountIdsOutOfBoundsException.class);
        verifyNoInteractions(accounts);
    }

    @Test
    void lookupAccountNamesReadsExactlyTheBound() {
        Set<UUID> ids = ids(LookupAccountNamesQuery.LOOKUP_ACCOUNT_NAMES_MAX_IDS);
        when(accounts.list(ids)).thenReturn(List.of());

        assertThat(service.lookupAccountNames(ids)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, ListPostingsQuery.LIST_POSTINGS_MAX_LIMIT + 1})
    void listPostingsRefusesALimitOutOfBounds(int limit) {
        assertThatThrownBy(() -> service.listPostings(UUID.randomUUID(), null, null, limit))
                .isInstanceOf(PostingPageSizeOutOfBoundsException.class)
                .hasMessage("limit must be between 1 and 500, was " + limit);
        verifyNoInteractions(accounts, postings);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, ListPostingsQuery.LIST_POSTINGS_MAX_LIMIT})
    void listPostingsReadsOneRowMoreThanALimitWithinBounds(int limit) {
        Account account = new Account("bounds", "Bounds", "EUR", BigDecimal.ZERO);
        when(accounts.find(account.getId())).thenReturn(Optional.of(account));

        assertThat(service.listPostings(account.getId(), null, null, limit).items())
                .isEmpty();
        verify(postings).listPage(account.getId(), null, null, limit + 1);
    }
}
