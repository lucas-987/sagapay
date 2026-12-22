package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.orchestrator.application.port.in.ApplyScreeningResultUseCase;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class FraudResultListener {

    private final ApplyScreeningResultUseCase applyScreeningResult;
    private final JsonMapper jsonMapper;

    public FraudResultListener(ApplyScreeningResultUseCase applyScreeningResult, JsonMapper jsonMapper) {
        this.applyScreeningResult = applyScreeningResult;
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(topics = "${kafka.topics.fraud-results}", groupId = "orchestrator-fraud")
    public void onFraudResult(String value) {
        applyScreeningResult.applyScreeningResult(parse(value));
    }

    private ScreeningResult parse(String value) {
        FraudResultMessage message;
        try {
            message = jsonMapper.readValue(value, FraudResultMessage.class);
        } catch (JacksonException e) {
            throw new MalformedFraudResultException("fraud result is not readable", e);
        }
        if (message == null || message.id() == null) {
            throw new MalformedFraudResultException("fraud result has no id");
        }
        FraudResultMessage.Payload data = message.data();
        if (data == null) {
            throw new MalformedFraudResultException("fraud result has no data");
        }
        return new ScreeningResult(
                message.id(),
                required(data.transferId(), "transferId"),
                required(data.decision(), "decision"),
                required(data.score(), "score"),
                required(data.reasons(), "reasons"));
    }

    private static <T> T required(T value, String field) {
        if (value == null) {
            throw new MalformedFraudResultException("fraud result has no " + field);
        }
        return value;
    }
}
