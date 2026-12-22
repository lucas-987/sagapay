package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep.Rejection;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Converts a step to its entity and back; the {@code (step, outcome)} of an entity names its kind. */
@Component
class TransferSagaStepMapper {

    private static final String SENDER_CONFIRMED_DETAIL = "{\"verification\":\"SENDER_CONFIRMED\"}";

    private record RejectionDetail(String ledgerStatus, String message) {}

    private record VerdictDetail(String decision, BigDecimal score, List<String> reasons) {}

    private final JsonMapper jsonMapper;

    TransferSagaStepMapper(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    TransferSagaStepEntity transferSagaStepEntityFromTransferSagaStep(TransferSagaStep step) {
        return new TransferSagaStepEntity(
                step.transferId(), step.at(), step.getName(), step.getOutcome(), detailOf(step), deadlineOf(step));
    }

    TransferSagaStep transferSagaStepFromTransferSagaStepEntity(TransferSagaStepEntity entity) {
        return switch (entity.getStep()) {
            case RESERVE -> reserveStepOf(entity);
            case SCREEN -> screenStepOf(entity);
            case CONFIRM -> confirmStepOf(entity);
            case POST -> postStepOf(entity);
            case RELEASE -> releaseStepOf(entity);
        };
    }

    private String detailOf(TransferSagaStep step) {
        if (step instanceof TransferSagaStep.Verdict verdict) {
            return jsonMapper.writeValueAsString(
                    new VerdictDetail(verdict.getDecision().name(), verdict.score(), verdict.reasons()));
        }
        if (step instanceof TransferSagaStep.Refusal refusal && refusal.rejection() != null) {
            Rejection rejection = refusal.rejection();
            return jsonMapper.writeValueAsString(new RejectionDetail(rejection.ledgerStatus(), rejection.message()));
        }
        if (step instanceof TransferSagaStep.Confirm.Confirmed) {
            return SENDER_CONFIRMED_DETAIL;
        }
        return null;
    }

    private static Instant deadlineOf(TransferSagaStep step) {
        return step instanceof TransferSagaStep.Wait wait ? wait.deadline() : null;
    }

    private TransferSagaStep reserveStepOf(TransferSagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case OK -> new TransferSagaStep.Reserve.Reserved(entity.getTransferId(), entity.getAt());
            case FAILED ->
                new TransferSagaStep.Reserve.Rejected(
                        entity.getTransferId(),
                        entity.getAt(),
                        entity.getDetail() == null ? null : rejectionOf(entity));
            default -> throw noKind(entity);
        };
    }

    private TransferSagaStep screenStepOf(TransferSagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case RETRY ->
                new TransferSagaStep.Screen.Opened(entity.getTransferId(), entity.getAt(), entity.getDeadline());
            case OK -> {
                VerdictDetail verdict = verdictOf(entity);
                yield new TransferSagaStep.Screen.Cleared(
                        entity.getTransferId(), entity.getAt(), verdict.score(), verdict.reasons());
            }
            case FAILED -> {
                VerdictDetail verdict = verdictOf(entity);
                yield new TransferSagaStep.Screen.FlaggedTooLate(
                        entity.getTransferId(), entity.getAt(), verdict.score(), verdict.reasons());
            }
            default -> throw noKind(entity);
        };
    }

    private TransferSagaStep confirmStepOf(TransferSagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case RETRY -> {
                VerdictDetail verdict = verdictOf(entity);
                yield new TransferSagaStep.Confirm.Opened(
                        entity.getTransferId(),
                        entity.getAt(),
                        entity.getDeadline(),
                        verdict.score(),
                        verdict.reasons());
            }
            case OK -> new TransferSagaStep.Confirm.Confirmed(entity.getTransferId(), entity.getAt());
            default -> throw noKind(entity);
        };
    }

    private TransferSagaStep postStepOf(TransferSagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case OK -> new TransferSagaStep.Post.Posted(entity.getTransferId(), entity.getAt());
            case FAILED ->
                new TransferSagaStep.Post.Rejected(entity.getTransferId(), entity.getAt(), rejectionOf(entity));
            default -> throw noKind(entity);
        };
    }

    private TransferSagaStep releaseStepOf(TransferSagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case RETRY -> new TransferSagaStep.Release.Pending(entity.getTransferId(), entity.getAt());
            case COMPENSATED -> new TransferSagaStep.Release.Released(entity.getTransferId(), entity.getAt());
            case FAILED ->
                new TransferSagaStep.Release.Rejected(entity.getTransferId(), entity.getAt(), rejectionOf(entity));
            default -> throw noKind(entity);
        };
    }

    private Rejection rejectionOf(TransferSagaStepEntity entity) {
        RejectionDetail detail = jsonMapper.readValue(requireDetail(entity), RejectionDetail.class);
        return new Rejection(detail.ledgerStatus(), detail.message());
    }

    private VerdictDetail verdictOf(TransferSagaStepEntity entity) {
        return jsonMapper.readValue(requireDetail(entity), VerdictDetail.class);
    }

    private static String requireDetail(TransferSagaStepEntity entity) {
        if (entity.getDetail() == null) {
            throw new IllegalStateException("saga step " + entity.getStep() + "/" + entity.getOutcome()
                    + " of transfer " + entity.getTransferId() + " has no detail");
        }
        return entity.getDetail();
    }

    private static IllegalStateException noKind(TransferSagaStepEntity entity) {
        return new IllegalStateException("no saga step kind for " + entity.getStep() + "/" + entity.getOutcome());
    }
}
