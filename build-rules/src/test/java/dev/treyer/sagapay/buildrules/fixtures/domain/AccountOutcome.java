package dev.treyer.sagapay.buildrules.fixtures.domain;

public sealed interface AccountOutcome {
    String owner();

    record Registered(String owner) implements AccountOutcome {}
}
