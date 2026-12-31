package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.orchestrator.application.LogFields;
import dev.treyer.sagapay.orchestrator.application.port.in.PurgeExpiredTransferEventsUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static net.logstash.logback.argument.StructuredArguments.kv;

/** Deletes the old rows of the outbox. Active in every profile: the table grows with every event. */
@Component
public class TransferEventPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(TransferEventPurgeJob.class);

    private final PurgeExpiredTransferEventsUseCase purgeExpiredTransferEventsUseCase;

    public TransferEventPurgeJob(PurgeExpiredTransferEventsUseCase purgeExpiredTransferEventsUseCase) {
        this.purgeExpiredTransferEventsUseCase = purgeExpiredTransferEventsUseCase;
    }

    /** The first run waits one interval, so that the application is ready before it deletes anything. */
    @Scheduled(initialDelayString = "${outbox.purge.interval-ms}", fixedDelayString = "${outbox.purge.interval-ms}")
    public void purgeExpiredTransferEvents() {
        int deleted = purgeExpiredTransferEventsUseCase.purgeExpiredTransferEvents();
        if (deleted > 0) {
            log.info("expired outbox rows deleted", kv(LogFields.DELETED_OUTBOX_ROW_COUNT, deleted));
        }
    }
}
