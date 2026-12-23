package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.application.port.out.PostingIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationIdempotencyPort;
import dev.treyer.sagapay.ledger.domain.PostingIdempotencyRecord;
import dev.treyer.sagapay.ledger.domain.ReservationIdempotencyRecord;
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
class TransferIdempotencyPostgresAdapter implements ReservationIdempotencyPort, PostingIdempotencyPort {

    private final TransferIdempotencyJpaRepository repository;
    private final JsonMapper jsonMapper;

    TransferIdempotencyPostgresAdapter(TransferIdempotencyJpaRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public boolean tryRegister(ReservationIdempotencyRecord reservationRecord) {
        return tryInsert(
                reservationRecord.transferId(),
                LedgerOperation.RESERVE,
                StoredReservation.fromReservationIdempotencyRecord(reservationRecord));
    }

    @Override
    public boolean tryRegister(PostingIdempotencyRecord postingRecord) {
        return tryInsert(
                postingRecord.transferId(),
                LedgerOperation.POST,
                StoredPosting.fromPostingIdempotencyRecord(postingRecord));
    }

    @Override
    public Optional<ReservationIdempotencyRecord> findReservationRecordOfTransfer(String transferId) {
        return findStoredResult(transferId, LedgerOperation.RESERVE, StoredReservation.class)
                .map(storedResult -> reservationIdempotencyRecordFromStoredReservation(transferId, storedResult));
    }

    @Override
    public Optional<PostingIdempotencyRecord> findPostingRecordOfTransfer(String transferId) {
        return findStoredResult(transferId, LedgerOperation.POST, StoredPosting.class)
                .map(storedResult -> new PostingIdempotencyRecord(
                        transferId,
                        new TransferRequest(
                                storedResult.fromAccountId(), storedResult.toAccountId(), storedResult.amount())));
    }

    private boolean tryInsert(String transferId, LedgerOperation operation, Object storedResult) {
        return repository.insertIfAbsent(transferId, operation.name(), jsonMapper.writeValueAsString(storedResult)) > 0;
    }

    private <T> Optional<T> findStoredResult(String transferId, LedgerOperation operation, Class<T> format) {
        return repository
                .findById(new TransferIdempotencyId(transferId, operation))
                .map(row -> jsonMapper.readValue(row.getResultJson(), format));
    }

    private static ReservationIdempotencyRecord reservationIdempotencyRecordFromStoredReservation(
            String transferId, StoredReservation storedResult) {
        ReservationResult result = switch (storedResult.status()) {
            case OK -> new ReservationResult.Ok(storedResult.reservationId(), storedResult.expiresAt());
            case INSUFFICIENT_FUNDS -> new ReservationResult.InsufficientFunds();
        };
        TransferRequest request =
                new TransferRequest(storedResult.fromAccountId(), storedResult.toAccountId(), storedResult.amount());
        return new ReservationIdempotencyRecord(transferId, request, result);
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

        static StoredReservation fromReservationIdempotencyRecord(ReservationIdempotencyRecord reservationRecord) {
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

        static StoredPosting fromPostingIdempotencyRecord(PostingIdempotencyRecord postingRecord) {
            TransferRequest request = postingRecord.request();
            return new StoredPosting(true, request.fromAccountId(), request.toAccountId(), request.amount());
        }
    }
}
