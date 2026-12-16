package dev.treyer.sagapay.ledger.domain;

/** What a transfer posted, so that a replay is answered without posting again. */
public record PostingIdempotencyRecord(String transferId, TransferRequest request) {

    public boolean isSameRequest(TransferRequest replayed) {
        return replayed.isSameRequest(request);
    }
}
