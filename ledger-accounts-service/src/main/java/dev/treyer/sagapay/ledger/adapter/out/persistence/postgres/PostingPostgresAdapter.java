package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.application.port.out.PostingStorePort;
import dev.treyer.sagapay.ledger.domain.Posting;
import dev.treyer.sagapay.ledger.domain.PostingCursor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
class PostingPostgresAdapter implements PostingStorePort {

    private final PostingJpaRepository repository;

    PostingPostgresAdapter(PostingJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public void post(Posting posting) {
        repository.save(posting);
    }

    @Override
    public List<Posting> listPage(UUID accountId, Instant from, PostingCursor after, int maxRows) {
        Instant afterCreatedAt = after == null ? null : after.createdAt();
        UUID afterId = after == null ? null : after.id();
        return repository.listPage(accountId, from, afterCreatedAt, afterId, PageRequest.of(0, maxRows));
    }
}
