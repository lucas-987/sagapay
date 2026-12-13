package dev.treyer.sagapay.buildrules.fixtures.application.port.out;

import java.util.List;
import java.util.Optional;

interface PostingStorePort {
    Optional<String> findById(String id);

    Optional<String> findForUpdate(String id);

    List<String> listByOwnerAndStatus(String owner);

    void save(String posting);

    void insertPosting(String posting);

    String getByOwner(String owner);

    String readByOwner(String owner);

    String queryByOwner(String owner);

    long countByOwner(String owner);

    long existsByOwner(String owner);
}

interface PostingStore {}

// Data a port carries, not a port: the verbs of the outbound ports are not open to it, whether a
// record or the sealed type of several.
sealed interface AccountChange {
    void save();

    record AccountRenaming() implements AccountChange {
        @Override
        public void save() {}
    }
}

record AccountSnapshot(String owner) {
    void save() {}
}
