package dev.treyer.sagapay.ledger.application.port.in;

import dev.treyer.sagapay.ledger.domain.AccountLookup;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface LookupAccountNamesQuery {

    /** Bounds the work of one read whichever adapter calls it; the REST contract declares the same bound. */
    int LOOKUP_ACCOUNT_NAMES_MAX_IDS = 50;

    /**
     * One entry per known id; an unknown id is left out.
     *
     * @throws AccountIdsOutOfBoundsException when no id or more than
     *     {@link #LOOKUP_ACCOUNT_NAMES_MAX_IDS} are given
     */
    List<AccountLookup> lookupAccountNames(Set<UUID> accountIds);
}
