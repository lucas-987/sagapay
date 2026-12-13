package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

import java.util.Optional;

public interface AccountStorePort {
    record Held(String owner) {}

    interface Receipt {}

    Optional<String> find(String id);

    Optional<String> lookupByOwner(String owner);

    boolean tryPost(String id);

    void register(String id);

    void save(String id);

    int computeHeldAmount(String id);
}
