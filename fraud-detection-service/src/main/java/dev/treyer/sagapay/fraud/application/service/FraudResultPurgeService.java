package dev.treyer.sagapay.fraud.application.service;

import dev.treyer.sagapay.fraud.application.port.in.PurgeExpiredFraudResultsUseCase;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultOutboxPort;
import org.springframework.stereotype.Service;

import java.time.Clock;

/**
 * Keeps what is recorded for publication from growing without bound. The results of the retention
 * period stay, to investigate a problem or to publish them again if the replication slot is lost.
 */
@Service
public class FraudResultPurgeService implements PurgeExpiredFraudResultsUseCase {

    private final FraudResultOutboxPort fraudResultOutbox;
    private final Clock clock;
    private final FraudResultPurgeSettings settings;

    public FraudResultPurgeService(
            FraudResultOutboxPort fraudResultOutbox, Clock clock, FraudResultPurgeSettings settings) {
        this.fraudResultOutbox = fraudResultOutbox;
        this.clock = clock;
        this.settings = settings;
    }

    @Override
    public int purgeExpiredFraudResults() {
        return fraudResultOutbox.purgeFraudResults(clock.instant().minus(settings.retention()), settings.batchSize());
    }
}
