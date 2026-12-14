package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

class FakeLedgerFundsPort implements LedgerFundsPort {

    private TransferReservationResult reservationResult =
            new TransferReservationResult.Ok(UUID.randomUUID(), Instant.now().plusSeconds(300));
    private RuntimeException reservationFailure;
    private RuntimeException postFailure;
    private int postTransferCallCount = 0;
    private RuntimeException releaseFailure;
    private final List<UUID> releasedReservations = new ArrayList<>();
    private UUID reservedRecipient;
    private UUID postedRecipient;
    private Runnable beforeReservationAnswer = () -> {};
    private Runnable beforePostAnswer = () -> {};

    /** Runs while the call is in flight, before the ledger answers: another actor acting on the transfer. */
    void beforeReservationAnswer(Runnable action) {
        this.beforeReservationAnswer = action;
    }

    void beforePostAnswer(Runnable action) {
        this.beforePostAnswer = action;
    }

    void willReserve(TransferReservationResult result) {
        this.reservationResult = result;
        this.reservationFailure = null;
    }

    void willFailReserve(RuntimeException failure) {
        this.reservationFailure = failure;
    }

    void willFailPost(RuntimeException failure) {
        this.postFailure = failure;
    }

    void willFailRelease(RuntimeException failure) {
        this.releaseFailure = failure;
    }

    /** The bean is shared by the whole test class. */
    void reset() {
        willReserve(new TransferReservationResult.Ok(
                UUID.randomUUID(), Instant.now().plusSeconds(300)));
        postFailure = null;
        postTransferCallCount = 0;
        releaseFailure = null;
        releasedReservations.clear();
        reservedRecipient = null;
        postedRecipient = null;
        beforeReservationAnswer = () -> {};
        beforePostAnswer = () -> {};
    }

    UUID reservedRecipient() {
        return reservedRecipient;
    }

    UUID postedRecipient() {
        return postedRecipient;
    }

    /** Reservation ids of every release call, failed ones included. */
    List<UUID> releaseCalls() {
        return releasedReservations;
    }

    int postTransferCallCount() {
        return postTransferCallCount;
    }

    @Override
    public TransferReservationResult reserveFunds(
            String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
        reservedRecipient = toAccountId;
        beforeReservationAnswer.run();
        if (reservationFailure != null) {
            throw reservationFailure;
        }
        return reservationResult;
    }

    @Override
    public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
        postTransferCallCount++;
        postedRecipient = toAccountId;
        beforePostAnswer.run();
        if (postFailure != null) {
            throw postFailure;
        }
    }

    @Override
    public void releaseReservation(String transferId, UUID reservationId) {
        releasedReservations.add(reservationId);
        if (releaseFailure != null) {
            throw releaseFailure;
        }
    }
}
