package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public sealed interface OutgoingAccountEvent permits OutgoingAccountEvent.AccountOpened, AccountClosure {
    String owner();

    boolean frozen();

    record AccountOpened(String owner, boolean frozen) implements OutgoingAccountEvent {}
}
