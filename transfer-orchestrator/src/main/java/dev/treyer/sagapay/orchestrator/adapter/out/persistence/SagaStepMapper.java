package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import dev.treyer.sagapay.orchestrator.domain.SagaStep;
import dev.treyer.sagapay.orchestrator.domain.SagaStep.Rejection;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Converts a step to its entity and back; the pair {@code (step, outcome)} of an entity names its kind. */
@Component
class SagaStepMapper {

    private static final String SENDER_CONFIRMED_DETAIL = "{\"verification\":\"SENDER_CONFIRMED\"}";

    private record RejectionDetail(String ledgerStatus, String message) {}

    private record VerdictDetail(String decision, BigDecimal score, List<String> reasons) {}

    private final JsonMapper jsonMapper;

    SagaStepMapper(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    SagaStepEntity sagaStepEntityFromSagaStep(SagaStep step) {
        return new SagaStepEntity(
                step.transferId(), step.at(), step.step(), step.outcome(), detailOf(step), deadlineOf(step));
    }

    SagaStep sagaStepFromSagaStepEntity(SagaStepEntity entity) {
        return switch (entity.getStep()) {
            case RESERVE -> reserveStepOf(entity);
            case SCREEN -> screenStepOf(entity);
            case CONFIRM -> confirmStepOf(entity);
            case POST -> postStepOf(entity);
            case RELEASE -> releaseStepOf(entity);
        };
    }

    private String detailOf(SagaStep step) {
        if (step instanceof SagaStep.Verdict verdict) {
            return jsonMapper.writeValueAsString(
                    new VerdictDetail(verdict.decision().name(), verdict.score(), verdict.reasons()));
        }
        if (step instanceof SagaStep.Refusal refusal && refusal.rejection() != null) {
            Rejection rejection = refusal.rejection();
            return jsonMapper.writeValueAsString(new RejectionDetail(rejection.ledgerStatus(), rejection.message()));
        }
        if (step instanceof SagaStep.Confirm.Confirmed) {
            return SENDER_CONFIRMED_DETAIL;
        }
        return null;
    }

    private static Instant deadlineOf(SagaStep step) {
        return step instanceof SagaStep.Wait wait ? wait.deadline() : null;
    }

    private SagaStep reserveStepOf(SagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case OK -> new SagaStep.Reserve.Reserved(entity.getTransferId(), entity.getAt());
            case FAILED ->
                new SagaStep.Reserve.Rejected(
                        entity.getTransferId(),
                        entity.getAt(),
                        entity.getDetail() == null ? null : rejectionOf(entity));
            default -> throw noKind(entity);
        };
    }

    private SagaStep screenStepOf(SagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case RETRY -> new SagaStep.Screen.Opened(entity.getTransferId(), entity.getAt(), entity.getDeadline());
            case OK -> {
                VerdictDetail verdict = verdictOf(entity);
                yield new SagaStep.Screen.Cleared(
                        entity.getTransferId(), entity.getAt(), verdict.score(), verdict.reasons());
            }
            case FAILED -> {
                VerdictDetail verdict = verdictOf(entity);
                yield new SagaStep.Screen.FlaggedTooLate(
                        entity.getTransferId(), entity.getAt(), verdict.score(), verdict.reasons());
            }
            default -> throw noKind(entity);
        };
    }

    private SagaStep confirmStepOf(SagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case RETRY -> {
                VerdictDetail verdict = verdictOf(entity);
                yield new SagaStep.Confirm.Opened(
                        entity.getTransferId(),
                        entity.getAt(),
                        entity.getDeadline(),
                        verdict.score(),
                        verdict.reasons());
            }
            case OK -> new SagaStep.Confirm.Confirmed(entity.getTransferId(), entity.getAt());
            default -> throw noKind(entity);
        };
    }

    private SagaStep postStepOf(SagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case OK -> new SagaStep.Post.Posted(entity.getTransferId(), entity.getAt());
            case FAILED -> new SagaStep.Post.Rejected(entity.getTransferId(), entity.getAt(), rejectionOf(entity));
            default -> throw noKind(entity);
        };
    }

    private SagaStep releaseStepOf(SagaStepEntity entity) {
        return switch (entity.getOutcome()) {
            case RETRY -> new SagaStep.Release.Pending(entity.getTransferId(), entity.getAt());
            case COMPENSATED -> new SagaStep.Release.Released(entity.getTransferId(), entity.getAt());
            case FAILED -> new SagaStep.Release.Rejected(entity.getTransferId(), entity.getAt(), rejectionOf(entity));
            default -> throw noKind(entity);
        };
    }

    private Rejection rejectionOf(SagaStepEntity entity) {
        RejectionDetail detail = jsonMapper.readValue(requireDetail(entity), RejectionDetail.class);
        return new Rejection(detail.ledgerStatus(), detail.message());
    }

    private VerdictDetail verdictOf(SagaStepEntity entity) {
        return jsonMapper.readValue(requireDetail(entity), VerdictDetail.class);
    }

    private static String requireDetail(SagaStepEntity entity) {
        if (entity.getDetail() == null) {
            throw new IllegalStateException("saga step " + entity.getStep() + "/" + entity.getOutcome()
                    + " of transfer " + entity.getTransferId() + " has no detail");
        }
        return entity.getDetail();
    }

    private static IllegalStateException noKind(SagaStepEntity entity) {
        return new IllegalStateException("no saga step kind for " + entity.getStep() + "/" + entity.getOutcome());
    }
}
