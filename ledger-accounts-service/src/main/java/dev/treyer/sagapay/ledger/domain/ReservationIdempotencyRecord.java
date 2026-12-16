package dev.treyer.sagapay.ledger.domain;

/** What a transfer asked to reserve and what it was answered, so that a replay gets that answer. */
public record ReservationIdempotencyRecord(String transferId, TransferRequest request, ReservationResult result) {

    public boolean isSameRequest(TransferRequest replayed) {
        return replayed.isSameRequest(request);
    }
}
