package dev.treyer.sagapay.ledger.application.port.out;

import dev.treyer.sagapay.ledger.domain.ReservationIdempotencyRecord;

import java.util.Optional;

/** What the ledger answered to each reservation, for its replays. A record is never changed. */
public interface ReservationIdempotencyPort {

    /** @return false when the transfer already has a reservation record, which stands. */
    boolean tryRegister(ReservationIdempotencyRecord reservationRecord);

    Optional<ReservationIdempotencyRecord> findReservationRecordOfTransfer(String transferId);
}
