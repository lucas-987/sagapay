package dev.treyer.sagapay.buildrules.fixtures.adapter.out.persistence.postgres;

import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountStorePort;

import java.util.Optional;

class AccountPostgresAdapter implements AccountStorePort {
    @Override
    public Optional<String> find(String id) {
        return Optional.empty();
    }

    @Override
    public Optional<String> lookupByOwner(String owner) {
        return Optional.empty();
    }

    @Override
    public boolean tryPost(String id) {
        return true;
    }

    @Override
    public void register(String id) {}

    @Override
    public void save(String id) {}

    @Override
    public int computeHeldAmount(String id) {
        return 0;
    }
}
