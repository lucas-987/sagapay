package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;

import java.util.UUID;

public interface LedgerFundsPort {

    TransferReservationResult reserveFunds(String transferId, UUID fromAccountId, UUID toAccountId, Money amount);

    void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount);

    /** Succeeds when the reservation is already released, expired or consumed. */
    void releaseReservation(String transferId, UUID reservationId);
}
