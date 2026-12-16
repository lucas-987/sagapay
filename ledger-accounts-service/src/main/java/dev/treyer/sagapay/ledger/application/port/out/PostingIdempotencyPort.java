package dev.treyer.sagapay.ledger.application.port.out;

import dev.treyer.sagapay.ledger.domain.PostingIdempotencyRecord;

import java.util.Optional;

/** What the ledger keeps of each transfer posted, to answer its replays. A record is never changed. */
public interface PostingIdempotencyPort {

    /** @return false when the transfer already has a posting record, which stands. */
    boolean tryRegister(PostingIdempotencyRecord postingRecord);

    Optional<PostingIdempotencyRecord> findPostingRecordOfTransfer(String transferId);
}
