package dev.treyer.sagapay.buildrules.fixtures.domain;

public sealed interface AccountMovement permits AccountMovement.Credit, AccountMovement.Closure {

    String owner();

    sealed interface Scored permits Credit.Deposit, Credit.Refund {
        int score();
    }

    sealed interface Credit extends AccountMovement permits Credit.Deposit, Credit.Refund {

        record Deposit(String owner, int score) implements Credit, Scored {}

        record Refund(String owner, int score) implements Credit, Scored {}
    }

    record Closure(String owner) implements AccountMovement {}
}
