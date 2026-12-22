package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public sealed interface OutgoingFundsEvent {
    String owner();

    final class FundsFrozen implements OutgoingFundsEvent {
        @Override
        public String owner() {
            return "";
        }
    }
}
