package dev.treyer.sagapay.orchestrator.application.port.in;

import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferCursor;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.util.List;
import java.util.UUID;

public interface ListTransfersUseCase {

    /** Bounds the rows of one page whichever adapter calls it; the REST contract declares the same bound. */
    int LIST_TRANSFERS_MAX_LIMIT = 200;

    enum Direction {
        SENT,
        RECEIVED,
        ALL
    }

    record Page(List<Transfer> items, TransferCursor next) {}

    /**
     * @throws TransferPageSizeOutOfBoundsException when {@code limit} is not between 1 and
     *     {@link #LIST_TRANSFERS_MAX_LIMIT}
     */
    Page listTransfers(UUID userId, Direction direction, TransferStatus status, TransferCursor after, int limit);
}
