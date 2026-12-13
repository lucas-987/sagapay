package dev.treyer.sagapay.buildrules.fixtures.domain;

class Accounting {}

class CurrenciesBalance {}

class AccountFailure extends RuntimeException {}

enum AccountKind {
    CURRENT;

    static AccountKind widen() {
        return CURRENT;
    }

    void narrow() {}
}

class AccountRouting {
    void reserve(AccountKind kind) {
        Runnable unnamed = new Runnable() {
            @Override
            public void run() {}
        };
        switch (kind) {
            case CURRENT -> unnamed.run();
        }
    }
}

class AccountDebits {
    void debitFromAccount(Account account) {}
}

class AccountJSONView {}

class AccountStreams {
    void reserveSSE() {}
}

class AccountsSummary {}

class MoneysSummary {}

class AccountRunnable implements Runnable {
    @Override
    public void run() {}

    void run(String owner) {}
}

class AccountWrappers {
    Boolean reserve() {
        return true;
    }

    static AccountWrappers fromage() {
        return null;
    }

    static AccountWrappers newInstance(Posting[] postings) {
        return null;
    }
}
