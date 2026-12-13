package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public sealed interface OutgoingMoneyEvent {
    String owner();

    sealed interface MoneyMovedEvent extends OutgoingMoneyEvent {
        record FundsReleased(String owner) implements MoneyMovedEvent {}
    }
}
