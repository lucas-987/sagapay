package dev.treyer.sagapay.buildrules.fixtures.application.service;

public sealed interface AccountNotice permits AccountNotice.Sent {

    String owner();

    record Sent(String owner) implements AccountNotice {}
}
