package dev.treyer.sagapay.orchestrator.application.port.out;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;

import java.time.Instant;
import java.util.Objects;

/**
 * What happened to a transfer: one type per event, none of which can be built without what its
 * contract requires.
 */
public sealed interface OutgoingTransferEvent {

    Transfer transfer();

    Instant occurredAt();

    record TransferInitiated(Transfer transfer, Instant occurredAt) implements OutgoingTransferEvent {
        public TransferInitiated {
            Objects.requireNonNull(transfer, "transfer");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }

    record FundsReserved(Transfer transfer, Instant occurredAt) implements OutgoingTransferEvent {
        public FundsReserved {
            Objects.requireNonNull(transfer, "transfer");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }

    record TransferPosted(Transfer transfer, Instant occurredAt) implements OutgoingTransferEvent {
        public TransferPosted {
            Objects.requireNonNull(transfer, "transfer");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }

    /** {@code confirmationDeadline}: the instant by which the sender must confirm the transfer. */
    record TransferBlocked(Transfer transfer, Instant occurredAt, Instant confirmationDeadline)
            implements OutgoingTransferEvent {
        public TransferBlocked {
            Objects.requireNonNull(transfer, "transfer");
            Objects.requireNonNull(occurredAt, "occurredAt");
            Objects.requireNonNull(confirmationDeadline, "confirmationDeadline");
        }
    }

    record TransferFailed(Transfer transfer, Instant occurredAt, TransferFailureReason reason)
            implements OutgoingTransferEvent {
        public TransferFailed {
            Objects.requireNonNull(transfer, "transfer");
            Objects.requireNonNull(occurredAt, "occurredAt");
            Objects.requireNonNull(reason, "reason");
        }
    }
}
