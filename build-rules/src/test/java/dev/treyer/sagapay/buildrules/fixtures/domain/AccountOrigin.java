package dev.treyer.sagapay.buildrules.fixtures.domain;

public sealed interface AccountOrigin permits AccountOrigin.Imported, AccountOrigin.Opened {

    String owner();

    record Opened(String owner) implements AccountOrigin {}

    final class Imported implements AccountOrigin {
        @Override
        public String owner() {
            return "";
        }
    }
}
