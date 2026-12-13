package dev.treyer.sagapay.ledger.application.port.out;

import dev.treyer.sagapay.ledger.domain.Reservation;

import java.math.BigDecimal;
import java.util.UUID;

public interface ReservationStorePort {

    void reserve(Reservation reservation);

    /** What the reservations still in force hold on the account. */
    BigDecimal computeHeldAmount(UUID accountId);

    /** @return false when the reservation is not an active one of this transfer. */
    boolean tryRelease(String transferId, UUID reservationId);

    /** Makes a debit conditional on a matching reservation, not just on the balance.
     * @return false when no active, unexpired reservation matches the transfer, both
     * accounts and the amount exactly. */
    boolean tryPost(String transferId, UUID accountId, UUID toAccountId, BigDecimal amount);

    /** Data hygiene only: reads already ignore expired reservations.
     * @return how many reservations were expired. */
    int expireOverdue();
}
