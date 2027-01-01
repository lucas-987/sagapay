package dev.treyer.sagapay.fraud.adapter.in.scheduler;

import dev.treyer.sagapay.fraud.application.LogFields;
import dev.treyer.sagapay.fraud.application.port.in.PurgeExpiredFraudResultsUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static net.logstash.logback.argument.StructuredArguments.kv;

/** Deletes the old rows of the outbox. Active in every profile: the table grows with every event. */
@Component
public class FraudResultPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(FraudResultPurgeJob.class);

    private final PurgeExpiredFraudResultsUseCase purgeExpiredFraudResultsUseCase;

    public FraudResultPurgeJob(PurgeExpiredFraudResultsUseCase purgeExpiredFraudResultsUseCase) {
        this.purgeExpiredFraudResultsUseCase = purgeExpiredFraudResultsUseCase;
    }

    /** The first run waits one interval, so that the application is ready before it deletes anything. */
    @Scheduled(initialDelayString = "${outbox.purge.interval-ms}", fixedDelayString = "${outbox.purge.interval-ms}")
    public void purgeExpiredFraudResults() {
        int deleted = purgeExpiredFraudResultsUseCase.purgeExpiredFraudResults();
        if (deleted > 0) {
            log.info("expired outbox rows deleted", kv(LogFields.DELETED_OUTBOX_ROW_COUNT, deleted));
        }
    }
}
