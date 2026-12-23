package dev.treyer.sagapay.buildrules.fixtures.domain;

public sealed interface AccountAlteration permits AccountAlteration.Debit, AccountAlteration.Freeze {

    String owner();

    String reason();

    String holder(int rank);

    sealed interface Debit extends AccountAlteration permits Debit.Withdrawal, Debit.Fee {

        record Withdrawal(String owner, String reason) implements Debit {
            @Override
            public String holder(int rank) {
                return owner;
            }
        }

        record Fee(String owner) implements Debit {
            @Override
            public String reason() {
                return owner;
            }

            @Override
            public String holder(int rank) {
                return owner;
            }
        }
    }

    record Freeze(String owner, String reason) implements AccountAlteration {
        @Override
        public String holder(int rank) {
            return owner;
        }
    }
}
