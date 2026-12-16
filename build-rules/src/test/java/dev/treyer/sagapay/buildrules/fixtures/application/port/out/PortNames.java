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

interface OutgoingAccountEventPublishingPort {
    void register(OutgoingAccountEvent event);
}

interface OutgoingAccountEventPort {
    void register(OutgoingAccountEvent event);
}

interface OutgoingFundsEventPublishingPort {
    void register(OutgoingAccountEvent event);
}

interface HasAccountPort {
    boolean hasAccount(String id);
}

interface RequireAccountPort {
    void require(String id);
}

interface RegisterMoneyPort {
    void register(String id);

    void register(int amount);
}

interface ExpireMoneyPort {
    void expire(String id);

    default void expire() {
        expire("");
    }

    static void register() {}
}

interface AccountHoldingPort {
    void register(String id);
}

interface RegisterPostingPort extends AccountHoldingPort {}

interface RegisterAccountPort extends AccountHoldingPort {
    @Override
    void register(String id);
}

interface ExpireAccountPort extends AccountHoldingPort {
    void expire(String id);
}

interface FundsStorePort {
    String owner();
}
