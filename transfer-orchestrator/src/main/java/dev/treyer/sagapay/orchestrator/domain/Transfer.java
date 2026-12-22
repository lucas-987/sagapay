package dev.treyer.sagapay.orchestrator.domain;

import dev.treyer.sagapay.common.domain.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Account ids are plain values: the accounts live in the ledger's database. */
@Entity
@Table(name = "transfers")
public class Transfer {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private UUID idempotencyKey;

    @Column(name = "sender_id", nullable = false, updatable = false)
    private UUID senderId;

    @Column(name = "sender_account_id", nullable = false, updatable = false)
    private UUID senderAccountId;

    @Column(name = "recipient_id", nullable = false, updatable = false)
    private UUID recipientId;

    @Column(name = "recipient_account_id", nullable = false, updatable = false)
    private UUID recipientAccountId;

    @Column(name = "amount", nullable = false, updatable = false, precision = 20, scale = 4)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "note", updatable = false, length = 200)
    private String note;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private TransferStatus status;

    @Column(name = "reservation_id")
    private UUID reservationId;

    @Column(name = "reservation_expires_at")
    private Instant reservationExpiresAt;

    @Column(name = "release_pending", nullable = false)
    private boolean releasePending;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_reason", length = 64)
    private TransferFailureReason failureReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "fraud_decision")
    private ScreeningDecision screeningDecision;

    @Column(name = "fraud_score", precision = 5, scale = 4)
    private BigDecimal screeningScore;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "fraud_reasons", columnDefinition = "text[]")
    private List<String> screeningReasons;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Transfer() {}

    public Transfer(
            UUID id,
            UUID idempotencyKey,
            UUID senderId,
            UUID senderAccountId,
            UUID recipientId,
            UUID recipientAccountId,
            BigDecimal amount,
            String currency,
            String note,
            Instant createdAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        this.senderId = Objects.requireNonNull(senderId, "senderId");
        this.senderAccountId = Objects.requireNonNull(senderAccountId, "senderAccountId");
        this.recipientId = Objects.requireNonNull(recipientId, "recipientId");
        this.recipientAccountId = Objects.requireNonNull(recipientAccountId, "recipientAccountId");
        this.amount = Objects.requireNonNull(amount, "amount");
        this.currency = Objects.requireNonNull(currency, "currency");
        this.note = note;
        this.status = TransferStatus.INITIATED;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = this.createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getIdempotencyKey() {
        return idempotencyKey;
    }

    public UUID getSenderId() {
        return senderId;
    }

    public UUID getSenderAccountId() {
        return senderAccountId;
    }

    public UUID getRecipientId() {
        return recipientId;
    }

    public UUID getRecipientAccountId() {
        return recipientAccountId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getNote() {
        return note;
    }

    public TransferStatus getStatus() {
        return status;
    }

    public UUID getReservationId() {
        return reservationId;
    }

    public Instant getReservationExpiresAt() {
        return reservationExpiresAt;
    }

    public boolean isReleasePending() {
        return releasePending;
    }

    public TransferFailureReason getFailureReason() {
        return failureReason;
    }

    /** The failure reason as {@code viewer} is shown it. */
    public Optional<TransferFailureReason> findFailureReasonVisibleTo(UUID viewer) {
        return Optional.ofNullable(failureReason).filter(reason -> SenderOnlyDetails.isVisibleTo(senderId, viewer));
    }

    /** Whether the transfer ended {@code FAILED} because the sender did not confirm in time. */
    public boolean hasFailedForExpiredConfirmation() {
        return status == TransferStatus.FAILED && failureReason == TransferFailureReason.VERIFICATION_EXPIRED;
    }

    public ScreeningDecision getScreeningDecision() {
        return screeningDecision;
    }

    public BigDecimal getScreeningScore() {
        return screeningScore;
    }

    public List<String> getScreeningReasons() {
        return screeningReasons;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public boolean isSameRequest(UUID recipientId, Money requested, String requestedNote) {
        return this.recipientId.equals(recipientId)
                && amount.compareTo(requested.amount()) == 0
                && currency.equals(requested.currency().getCurrencyCode())
                && Objects.equals(note, requestedNote);
    }

    // No status setter: transitions go through conditional updates, which a
    // load-mutate-save would race.
}
