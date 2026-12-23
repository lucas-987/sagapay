package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

record AccountClosure(String owner, boolean frozen) implements OutgoingAccountEvent {}
