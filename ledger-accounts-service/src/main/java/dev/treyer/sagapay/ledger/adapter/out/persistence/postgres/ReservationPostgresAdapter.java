package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.application.port.out.ReservationStorePort;
import dev.treyer.sagapay.ledger.domain.Reservation;
import dev.treyer.sagapay.ledger.domain.ReservationStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

@Component
class ReservationPostgresAdapter implements ReservationStorePort {

    private final ReservationJpaRepository repository;

    ReservationPostgresAdapter(ReservationJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public void reserve(Reservation reservation) {
        repository.save(reservation);
    }

    @Override
    public BigDecimal computeHeldAmount(UUID accountId) {
        return repository.sumAmountByAccountIdAndStatus(accountId, ReservationStatus.ACTIVE);
    }

    @Override
    public boolean tryRelease(String transferId, UUID reservationId) {
        return repository.updateStatusByReservationId(
                        transferId, reservationId, ReservationStatus.ACTIVE, ReservationStatus.RELEASED)
                > 0;
    }

    @Override
    public boolean tryPost(String transferId, UUID accountId, UUID toAccountId, BigDecimal amount) {
        return repository.consumeIfMatching(
                        transferId,
                        accountId,
                        toAccountId,
                        amount,
                        ReservationStatus.ACTIVE,
                        ReservationStatus.CONSUMED)
                > 0;
    }

    @Override
    public int expireOverdue() {
        return repository.expireOverdue(ReservationStatus.ACTIVE, ReservationStatus.EXPIRED);
    }
}
