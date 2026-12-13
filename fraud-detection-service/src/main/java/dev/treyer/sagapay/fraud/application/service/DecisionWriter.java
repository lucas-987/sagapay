package dev.treyer.sagapay.fraud.application.service;

import dev.treyer.sagapay.fraud.application.port.out.FraudCaseStorePort;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.application.port.out.TransferEventClaimPort;
import dev.treyer.sagapay.fraud.domain.FraudAssessment;
import dev.treyer.sagapay.fraud.domain.FraudCase;
import dev.treyer.sagapay.fraud.domain.FraudDecision;
import dev.treyer.sagapay.fraud.domain.SenderActivity;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * The one transaction of an evaluation. A separate bean: {@code @Transactional} is ignored on
 * calls within the same class.
 */
@Component
class DecisionWriter {

    static final String CONSUMER = "fraud-screening";

    private final TransferEventClaimPort transferEventClaim;
    private final FraudCaseStorePort fraudCaseStore;
    private final FraudResultPublishingPort fraudResultPublishing;
    private final Clock clock;

    DecisionWriter(
            TransferEventClaimPort transferEventClaim,
            FraudCaseStorePort fraudCaseStore,
            FraudResultPublishingPort fraudResultPublishing,
            Clock clock) {
        this.transferEventClaim = transferEventClaim;
        this.fraudCaseStore = fraudCaseStore;
        this.fraudResultPublishing = fraudResultPublishing;
        this.clock = clock;
    }

    /** @return false when the event was already handled, in which case nothing is written. */
    @Transactional
    boolean tryRecord(TransferWithReservedFunds transfer, SenderActivity activity, FraudAssessment assessment) {
        if (!transferEventClaim.tryMarkProcessed(transfer.eventId(), CONSUMER)) {
            return false;
        }
        if (assessment.decision() == FraudDecision.FLAGGED) {
            fraudCaseStore.initiate(new FraudCase(
                    transfer.transferId(),
                    transfer.senderId(),
                    transfer.amount(),
                    assessment.score(),
                    assessment.reasons(),
                    activity));
        }
        fraudResultPublishing.enqueue(
                OutgoingFraudResultEvent.fromFraudAssessment(transfer, assessment, clock.instant()));
        return true;
    }
}
