package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.in.PurgeExpiredTransferEventsUseCase;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventOutboxPort;
import org.springframework.stereotype.Service;

import java.time.Clock;

/**
 * Keeps what is recorded for publication from growing without bound. The events of the retention
 * period stay, to investigate a problem or to publish them again if the replication slot is lost.
 */
@Service
public class TransferEventPurgeService implements PurgeExpiredTransferEventsUseCase {

    private final TransferEventOutboxPort transferEventOutbox;
    private final Clock clock;
    private final TransferEventPurgeSettings settings;

    public TransferEventPurgeService(
            TransferEventOutboxPort transferEventOutbox, Clock clock, TransferEventPurgeSettings settings) {
        this.transferEventOutbox = transferEventOutbox;
        this.clock = clock;
        this.settings = settings;
    }

    @Override
    public int purgeExpiredTransferEvents() {
        return transferEventOutbox.purgeTransferEvents(
                clock.instant().minus(settings.retention()), settings.batchSize());
    }
}
