package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public sealed interface OutgoingStatementEvent permits OutgoingStatementEvent.Monthly {
    String owner();

    sealed interface Monthly extends OutgoingStatementEvent permits Monthly.Issued {
        record Issued(String owner) implements Monthly {}
    }
}
