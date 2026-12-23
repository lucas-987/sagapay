package dev.treyer.sagapay.buildrules.fixtures.application.service;

import dev.treyer.sagapay.buildrules.fixtures.application.port.in.ReserveFundsUseCase;
import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountStorePort;

record ReservationSettings(long ttlMs) {}

class FundsReserver implements ReserveFundsUseCase {
    @Override
    public void reserveFunds() {}
}

class PostingService {
    void widen() {}
}

abstract class PostingStorageService implements AccountStorePort {}
