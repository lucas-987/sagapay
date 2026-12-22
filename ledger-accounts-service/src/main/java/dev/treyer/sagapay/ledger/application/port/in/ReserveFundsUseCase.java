package dev.treyer.sagapay.ledger.application.port.in;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.domain.ReservationResult;

import java.util.UUID;

public interface ReserveFundsUseCase {
    ReservationResult reserveFunds(String transferId, UUID fromAccountId, UUID toAccountId, Money amount);
}
