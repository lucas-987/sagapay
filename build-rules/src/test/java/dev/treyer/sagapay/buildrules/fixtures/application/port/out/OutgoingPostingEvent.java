package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public sealed interface OutgoingPostingEvent {
    String owner();

    String amount();

    String currency(String locale);

    static String postedAt() {
        return "";
    }

    record PostingAccepted(String owner, String amount, String currency, String postedAt)
            implements OutgoingPostingEvent {
        @Override
        public String currency(String locale) {
            return currency;
        }
    }

    record PostingRefused(String owner, String currency, String postedAt) implements OutgoingPostingEvent {
        @Override
        public String amount() {
            return "";
        }

        @Override
        public String currency(String locale) {
            return currency;
        }
    }
}
