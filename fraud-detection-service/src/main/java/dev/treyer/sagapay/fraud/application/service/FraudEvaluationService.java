package dev.treyer.sagapay.fraud.application.service;

import dev.treyer.sagapay.fraud.application.LogFields;
import dev.treyer.sagapay.fraud.application.port.in.EvaluateTransferUseCase;
import dev.treyer.sagapay.fraud.application.port.in.RecordPostedTransferUseCase;
import dev.treyer.sagapay.fraud.application.port.out.SenderHistoryStorePort;
import dev.treyer.sagapay.fraud.domain.FraudAssessment;
import dev.treyer.sagapay.fraud.domain.FraudScorer;
import dev.treyer.sagapay.fraud.domain.SenderActivity;
import dev.treyer.sagapay.fraud.domain.TransferToEvaluate;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Counts the transfer only after the commit, since Redis cannot join the Postgres transaction. A
 * lost count is an accepted under-count: a heuristic moving no money prefers it to counting a
 * rolled-back decision. A failure there is not raised, as deduplication would skip the retry.
 *
 * <p>A recipient joins the history once posted, so that a blocked transfer left to expire does not
 * pass when sent again. Nothing deduplicates that update and it is idempotent: its failure is raised.
 */
@Service
class FraudEvaluationService implements EvaluateTransferUseCase, RecordPostedTransferUseCase {

    private static final Logger log = LoggerFactory.getLogger(FraudEvaluationService.class);

    private final SenderHistoryStorePort senderHistoryStore;
    private final FraudScorer scorer;
    private final FraudDecisionWriter decisionWriter;

    FraudEvaluationService(
            SenderHistoryStorePort senderHistoryStore, FraudScorer scorer, FraudDecisionWriter decisionWriter) {
        this.senderHistoryStore = senderHistoryStore;
        this.scorer = scorer;
        this.decisionWriter = decisionWriter;
    }

    @Override
    public void evaluateTransfer(TransferWithReservedFunds transfer) {
        SenderActivity activity = senderHistoryStore.getSenderActivity(transfer.senderId());
        FraudAssessment assessment =
                scorer.evaluate(new TransferToEvaluate(transfer.recipientId(), transfer.amount()), activity);
        if (!decisionWriter.tryRecordDecision(transfer, activity, assessment)) {
            log.info("duplicate transfer event skipped", kv(LogFields.TRANSFER_ID, transfer.transferId()));
            return;
        }
        log.info(
                "fraud decision stored",
                kv(LogFields.TRANSFER_ID, transfer.transferId()),
                kv(LogFields.FRAUD_DECISION, assessment.decision()),
                kv(LogFields.FRAUD_SCORE, assessment.score()));
        recordInSenderHistoryOrLogFailure(transfer);
    }

    @Override
    public void recordPostedTransfer(UUID senderId, UUID recipientId) {
        senderHistoryStore.recordRecipient(senderId, recipientId);
    }

    private void recordInSenderHistoryOrLogFailure(TransferWithReservedFunds transfer) {
        try {
            senderHistoryStore.recordTransfer(transfer.senderId(), transfer.transferId());
        } catch (RuntimeException e) {
            log.warn(
                    "sender history update failed after the decision was committed",
                    kv(LogFields.TRANSFER_ID, transfer.transferId()),
                    kv(LogFields.SENDER_ID, transfer.senderId()),
                    e);
        }
    }
}
