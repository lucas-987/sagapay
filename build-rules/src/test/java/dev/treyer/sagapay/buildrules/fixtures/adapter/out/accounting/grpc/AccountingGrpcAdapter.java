package dev.treyer.sagapay.buildrules.fixtures.adapter.out.accounting.grpc;

import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountingClientPort;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountingException;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountingHoldPort;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountingRejectedException;
import dev.treyer.sagapay.buildrules.fixtures.domain.AccountingFailedException;
import dev.treyer.sagapay.buildrules.fixtures.v1.AccountingServiceGrpc.AccountingServiceBlockingStub;

public class AccountingGrpcAdapter implements AccountingClientPort, AccountingHoldPort {

    private final AccountingServiceBlockingStub stub = new AccountingServiceBlockingStub();
    private final FundsRegistry registry = new FundsRegistry();

    @Override
    public void reserveFunds(String id) {
        if (id.isEmpty()) {
            throw new AccountingRejectedException();
        }
        stub.reserveFunds(id);
    }

    @Override
    public void releaseReservation(String id) {
        Runnable call = () -> stub.releaseReservation(id);
        call.run();
    }

    @Override
    public void holdFunds(String id) {
        if (id.isEmpty()) {
            throw new AccountingException();
        }
        throw new AccountingFailedException();
    }

    @Override
    public void lockFunds(String id) {
        registry.lockFunds(id);
    }

    @Override
    public void freezeFunds(String id) {
        stub.freezeFunds(id);
    }

    private static final class FundsRegistry {

        void lockFunds(String id) {}
    }
}
