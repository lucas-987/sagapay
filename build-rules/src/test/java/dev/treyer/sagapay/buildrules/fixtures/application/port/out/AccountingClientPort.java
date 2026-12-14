package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

public interface AccountingClientPort {
    void reserveFunds(String id);

    void releaseReservation(String id);
}
