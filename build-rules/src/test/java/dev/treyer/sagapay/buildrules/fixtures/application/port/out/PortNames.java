package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

import java.util.Optional;

interface FundsReservationPort {
    void register(String id);

    void expire(String id);
}

interface ReserveFundsPort {
    boolean tryReserve(String id);
}

interface FindAccountPort {
    Optional<String> find(String id);
}

interface AccountPort {
    void register(String id);
}

interface AccountFundsPort {
    void register(String id);
}

interface WidgetStorePort {
    void register(String id);
}

interface ReserveAccountFundsPort {
    void reserve(String id);

    void expire(String id);
}

interface LoadAccountPort {
    Optional<String> find(String id);
}

interface ReserveWidgetPort {
    void reserve(String id);
}
