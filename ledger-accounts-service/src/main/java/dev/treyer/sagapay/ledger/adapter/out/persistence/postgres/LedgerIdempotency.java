package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;

/** Insert-only, enforced by the database role's grants. */
@Entity
@Table(name = "ledger_idempotency")
public class LedgerIdempotency {

    @EmbeddedId
    private LedgerIdempotencyId id;

    @Column(name = "result_json", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String resultJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected LedgerIdempotency() {}

    public String getResultJson() {
        return resultJson;
    }
}
