package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public interface AccountingHoldPort {
    void reserveFunds(String id);

    void holdFunds(String id);

    void lockFunds(String id);

    void freezeFunds(String id);
}
