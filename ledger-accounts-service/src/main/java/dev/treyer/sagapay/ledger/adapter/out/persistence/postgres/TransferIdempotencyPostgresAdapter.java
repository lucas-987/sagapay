package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.application.port.out.TransferIdempotencyPort;
import dev.treyer.sagapay.ledger.domain.PostingRecord;
import dev.treyer.sagapay.ledger.domain.ReservationRecord;
import dev.treyer.sagapay.ledger.domain.ReservationResult;
import dev.treyer.sagapay.ledger.domain.TransferRequest;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Keeps each record as JSON. The records already stored fix the names and order of the fields. */
@Component
class TransferIdempotencyPostgresAdapter implements TransferIdempotencyPort {

    private final LedgerIdempotencyJpaRepository repository;
    private final JsonMapper jsonMapper;

    TransferIdempotencyPostgresAdapter(LedgerIdempotencyJpaRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public boolean tryRegister(ReservationRecord reservationRecord) {
        return tryInsert(
                reservationRecord.transferId(),
                LedgerOperation.RESERVE,
                StoredReservation.fromReservationRecord(reservationRecord));
    }

    @Override
    public boolean tryRegister(PostingRecord postingRecord) {
        return tryInsert(
                postingRecord.transferId(), LedgerOperation.POST, StoredPosting.fromPostingRecord(postingRecord));
    }

    @Override
    public Optional<ReservationRecord> findReservationRecord(String transferId) {
        return findStored(transferId, LedgerOperation.RESERVE, StoredReservation.class)
                .map(stored -> reservationRecordFromStoredReservation(transferId, stored));
    }

    @Override
    public Optional<PostingRecord> findPostingRecord(String transferId) {
        return findStored(transferId, LedgerOperation.POST, StoredPosting.class)
                .map(stored -> new PostingRecord(
                        transferId,
                        new TransferRequest(stored.fromAccountId(), stored.toAccountId(), stored.amount())));
    }

    private boolean tryInsert(String transferId, LedgerOperation operation, Object stored) {
        return repository.insertIfAbsent(transferId, operation.name(), jsonMapper.writeValueAsString(stored)) > 0;
    }

    private <T> Optional<T> findStored(String transferId, LedgerOperation operation, Class<T> format) {
        return repository
                .findById(new LedgerIdempotencyId(transferId, operation))
                .map(row -> jsonMapper.readValue(row.getResultJson(), format));
    }

    private static ReservationRecord reservationRecordFromStoredReservation(
            String transferId, StoredReservation stored) {
        ReservationResult result = switch (stored.status()) {
            case OK -> new ReservationResult.Ok(stored.reservationId(), stored.expiresAt());
            case INSUFFICIENT_FUNDS -> new ReservationResult.InsufficientFunds();
        };
        TransferRequest request = new TransferRequest(stored.fromAccountId(), stored.toAccountId(), stored.amount());
        return new ReservationRecord(transferId, request, result);
    }

    // Its own names for the outcomes: renaming a domain type must not change what is stored.
    private enum StoredReservationStatus {
        OK,
        INSUFFICIENT_FUNDS
    }

    // A flat record rather than the sealed result type: no polymorphic Jackson setup.
    private record StoredReservation(
            StoredReservationStatus status,
            UUID reservationId,
            Instant expiresAt,
            UUID fromAccountId,
            UUID toAccountId,
            BigDecimal amount) {

        static StoredReservation fromReservationRecord(ReservationRecord reservationRecord) {
            UUID from = reservationRecord.request().fromAccountId();
            UUID to = reservationRecord.request().toAccountId();
            BigDecimal amount = reservationRecord.request().amount();
            return switch (reservationRecord.result()) {
                case ReservationResult.Ok ok ->
                    new StoredReservation(
                            StoredReservationStatus.OK, ok.reservationId(), ok.expiresAt(), from, to, amount);
                case ReservationResult.InsufficientFunds ignored ->
                    new StoredReservation(StoredReservationStatus.INSUFFICIENT_FUNDS, null, null, from, to, amount);
            };
        }
    }

    // Only a post that happened is recorded, yet the stored records carry the flag.
    private record StoredPosting(boolean posted, UUID fromAccountId, UUID toAccountId, BigDecimal amount) {

        static StoredPosting fromPostingRecord(PostingRecord postingRecord) {
            TransferRequest request = postingRecord.request();
            return new StoredPosting(true, request.fromAccountId(), request.toAccountId(), request.amount());
        }
    }
}
