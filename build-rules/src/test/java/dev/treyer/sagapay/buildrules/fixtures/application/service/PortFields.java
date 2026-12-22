package dev.treyer.sagapay.buildrules.fixtures.application.service;

import dev.treyer.sagapay.buildrules.fixtures.application.port.in.ReserveFundsUseCase;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountDraft;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountHistoryPort;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountStorePort;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.OutgoingAccountEvent;

import java.util.List;

class AccountFieldsAfterPorts {
    AccountStorePort accountStore;
    static AccountStorePort accountStores;
    AccountHistoryPort accountHistory;
    AccountHistoryPort accountHistories;
}

// Only a field whose own type is a port takes its name from it.
class AccountFieldsOfOtherTypes {
    ReserveFundsUseCase accounts;
    OutgoingAccountEvent closed;
    AccountDraft pending;
    AccountStorePort.Held owner;
    List<AccountStorePort> stores;
    AccountStorePort.Receipt receipt;
    AccountStorePort.Receipt latest;
}

// The field the compiler makes for a captured variable has no name of ours to judge.
class AccountCaptures {
    void register(AccountStorePort store) {
        class AccountCapture {
            void register() {
                store.register("");
            }
        }
        new AccountCapture().register();
    }
}

class AccountFieldsNamedFreely {
    AccountStorePort accounts;
    AccountStorePort accountStorePort;
    static AccountHistoryPort history;
}

record AccountHoldings(AccountStorePort store) {}
