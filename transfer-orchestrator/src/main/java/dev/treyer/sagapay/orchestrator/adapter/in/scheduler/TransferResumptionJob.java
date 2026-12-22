package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.orchestrator.application.LogFields;
import dev.treyer.sagapay.orchestrator.application.port.in.ResumeStuckTransfersUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Resumes transfers left in {@code INITIATED} or {@code CLEARED} by a crash, a
 * lost background task or an unavailable ledger, and releases the reservation of
 * {@code FAILED} transfers whose release is still pending. Active in every profile: a
 * stuck saga is a production concern.
 */
@Component
public class TransferResumptionJob {

    private static final Logger log = LoggerFactory.getLogger(TransferResumptionJob.class);

    private final ResumeStuckTransfersUseCase resumeStuckTransfersUseCase;

    public TransferResumptionJob(ResumeStuckTransfersUseCase resumeStuckTransfersUseCase) {
        this.resumeStuckTransfersUseCase = resumeStuckTransfersUseCase;
    }

    /** {@code fixedDelay}, so a slow run cannot overlap with the next one. */
    @Scheduled(fixedDelayString = "${saga.resumption.interval-ms:60000}")
    public void resumeStuckTransfers() {
        int resumed = resumeStuckTransfersUseCase.resumeStuckTransfers();
        if (resumed > 0) {
            log.info("stuck transfers resumed", kv(LogFields.RESUMED_TRANSFER_COUNT, resumed));
        }
    }
}
