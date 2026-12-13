package dev.treyer.sagapay.ledger.application.port.out;

import dev.treyer.sagapay.ledger.domain.PostingRecord;
import dev.treyer.sagapay.ledger.domain.ReservationRecord;

import java.util.Optional;

/** What the ledger keeps of each call, to answer its replays. A record is never changed. */
public interface TransferIdempotencyPort {

    /** @return false when the transfer already has a reservation record, which stands. */
    boolean tryRegister(ReservationRecord reservationRecord);

    /** @return false when the transfer already has a posting record, which stands. */
    boolean tryRegister(PostingRecord postingRecord);

    Optional<ReservationRecord> findReservationRecord(String transferId);

    Optional<PostingRecord> findPostingRecord(String transferId);
}
