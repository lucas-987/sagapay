package dev.treyer.sagapay.buildrules.fixtures.application.service;

import dev.treyer.sagapay.buildrules.fixtures.application.port.in.ReserveFundsUseCase;

record ReservationSettings(long ttlMs) {}

class FundsReserver implements ReserveFundsUseCase {
    @Override
    public void reserveFunds() {}
}

class PostingService {
    void widen() {}
}
