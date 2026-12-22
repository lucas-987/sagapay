package dev.treyer.sagapay.buildrules.fixtures.domain;

import java.util.List;

class AccountOf {
    static AccountOf of(String owner) {
        return null;
    }
}

class AccountHiddenFactory {
    private static AccountHiddenFactory of(String owner) {
        return null;
    }
}

class AccountOfOwner {
    static AccountOfOwner ofOwner(String owner) {
        return null;
    }
}

class AccountFactory {
    static AccountFactory newInstance(Posting posting) {
        return null;
    }
}

class AccountListFactory {
    static AccountListFactory newInstance(List<Posting> postings) {
        return null;
    }

    static AccountListFactory fromOwners(List<Posting> postings) {
        return null;
    }
}

class AccountOwnFactory {
    static AccountOwnFactory newInstance(AccountOwnFactory other, int[] owners, List<String> names) {
        return null;
    }
}

class AccountOtherFactory {
    static Account newInstance(String owner) {
        return null;
    }
}

class AccountInstanceFactory {
    AccountInstanceFactory newInstance() {
        return this;
    }
}

class AccountConversions {
    static AccountConversions fromOwner(Posting posting) {
        return null;
    }

    static String toPlainString(Posting posting) {
        return null;
    }

    String toOwner() {
        return null;
    }

    void toSettings() {}
}
