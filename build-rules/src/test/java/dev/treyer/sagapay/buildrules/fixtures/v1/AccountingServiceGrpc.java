package dev.treyer.sagapay.buildrules.fixtures.v1;

/** The shape of a generated gRPC service: its stub has one method per RPC. */
public final class AccountingServiceGrpc {

    private AccountingServiceGrpc() {}

    public static final class AccountingServiceBlockingStub extends AbstractAccountingStub {

        public void reserveFunds(String id) {}

        public void releaseReservation(String id) {}
    }
}
