package dev.treyer.sagapay.ledger.domain;

import java.time.Instant;
import java.util.UUID;

public sealed interface ReservationResult {
    record Ok(UUID reservationId, Instant expiresAt) implements ReservationResult {}

    record InsufficientFunds() implements ReservationResult {}
}
