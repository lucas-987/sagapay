package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepName;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepOutcome;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** A row of {@code saga_steps}: every kind of step shares its columns. */
@Entity
@Table(name = "saga_steps")
class TransferSagaStepEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "transfer_id", nullable = false, updatable = false)
    private UUID transferId;

    @Column(name = "at", nullable = false, updatable = false)
    private Instant at;

    @Enumerated(EnumType.STRING)
    @Column(name = "step", nullable = false, updatable = false, length = 16)
    private TransferSagaStepName step;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, updatable = false, length = 16)
    private TransferSagaStepOutcome outcome;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "detail", updatable = false, columnDefinition = "jsonb")
    private String detail;

    @Column(name = "deadline", updatable = false)
    private Instant deadline;

    protected TransferSagaStepEntity() {}

    TransferSagaStepEntity(
            UUID transferId,
            Instant at,
            TransferSagaStepName step,
            TransferSagaStepOutcome outcome,
            String detail,
            Instant deadline) {
        this.transferId = transferId;
        this.at = at;
        this.step = step;
        this.outcome = outcome;
        this.detail = detail;
        this.deadline = deadline;
    }

    UUID getTransferId() {
        return transferId;
    }

    Instant getAt() {
        return at;
    }

    TransferSagaStepName getStep() {
        return step;
    }

    TransferSagaStepOutcome getOutcome() {
        return outcome;
    }

    String getDetail() {
        return detail;
    }

    Instant getDeadline() {
        return deadline;
    }
}
