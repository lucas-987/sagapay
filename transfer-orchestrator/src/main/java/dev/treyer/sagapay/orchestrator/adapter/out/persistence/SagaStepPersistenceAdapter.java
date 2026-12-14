package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
class SagaStepPersistenceAdapter implements TransferSagaStepStorePort {

    private final SagaStepRepository repository;
    private final SagaStepMapper mapper;

    SagaStepPersistenceAdapter(SagaStepRepository repository, SagaStepMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    @Override
    public void save(TransferSagaStep step) {
        repository.save(mapper.sagaStepEntityFromSagaStep(step));
    }

    @Override
    public List<TransferSagaStep> listStepsOfTransfer(UUID transferId) {
        return repository.findByTransferIdOrderByAtAscIdAsc(transferId).stream()
                .map(mapper::sagaStepFromSagaStepEntity)
                .toList();
    }
}
