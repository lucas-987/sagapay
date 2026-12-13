package dev.treyer.sagapay.buildrules.fixtures.domain;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

class AccountVerbs {
    void widen() {}

    void tryWiden() {}

    boolean tryReserve() {
        return true;
    }
}

class AccountWords {
    void reserveJson() {}

    void reserveSweep() {}

    void save() {}
}

class AccountPredicates {
    boolean reserve() {
        return true;
    }

    void isReserved() {}

    int hasPostings() {
        return 0;
    }
}

class AccountQueries {
    Account findAccount() {
        return null;
    }

    Optional<Account> getAccount() {
        return Optional.empty();
    }

    Account listAccounts() {
        return null;
    }

    List<Account> listOpenAccounts() {
        return List.of();
    }

    PostingPage listPostings() {
        return null;
    }

    String[] listOwners() {
        return new String[0];
    }

    Stream<Account> listClosedAccounts() {
        return Stream.empty();
    }

    Optional<Account> findOwnerAccount() {
        return Optional.empty();
    }
}

class PostingPage {}
