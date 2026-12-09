package dev.treyer.sagapay.fraud.application.service;

import dev.treyer.sagapay.fraud.application.port.out.FraudCasePort;
import dev.treyer.sagapay.fraud.application.port.out.OutboxPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.application.port.out.ProcessedEventPort;
import dev.treyer.sagapay.fraud.domain.FraudAssessment;
import dev.treyer.sagapay.fraud.domain.FraudCase;
import dev.treyer.sagapay.fraud.domain.FraudDecision;
import dev.treyer.sagapay.fraud.domain.ReservedTransfer;
import dev.treyer.sagapay.fraud.domain.SenderActivity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * The one transaction of a screening. A separate bean: {@code @Transactional} is ignored on
 * calls within the same class.
 */
@Component
class DecisionWriter {

    static final String CONSUMER = "fraud-screening";

    private final ProcessedEventPort processedEvents;
    private final FraudCasePort cases;
    private final OutboxPort outbox;
    private final Clock clock;

    DecisionWriter(ProcessedEventPort processedEvents, FraudCasePort cases, OutboxPort outbox, Clock clock) {
        this.processedEvents = processedEvents;
        this.cases = cases;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** @return false when the event was already handled, in which case nothing is written. */
    @Transactional
    boolean tryStore(ReservedTransfer transfer, SenderActivity activity, FraudAssessment assessment) {
        if (!processedEvents.tryMarkProcessed(transfer.eventId(), CONSUMER)) {
            return false;
        }
        if (assessment.decision() == FraudDecision.FLAGGED) {
            cases.open(new FraudCase(
                    transfer.transferId(),
                    transfer.senderId(),
                    transfer.amount(),
                    assessment.score(),
                    assessment.reasons(),
                    activity));
        }
        outbox.save(OutgoingFraudResultEvent.fromFraudAssessment(transfer, assessment, clock.instant()));
        return true;
    }
}
