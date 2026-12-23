package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
class TransferSagaStepPostgresAdapter implements TransferSagaStepStorePort {

    private final TransferSagaStepJpaRepository repository;
    private final TransferSagaStepMapper mapper;

    TransferSagaStepPostgresAdapter(TransferSagaStepJpaRepository repository, TransferSagaStepMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    @Override
    public void save(TransferSagaStep step) {
        repository.save(mapper.transferSagaStepEntityFromTransferSagaStep(step));
    }

    @Override
    public List<TransferSagaStep> listStepsOfTransfer(UUID transferId) {
        return repository.findByTransferIdOrderByAtAscIdAsc(transferId).stream()
                .map(mapper::transferSagaStepFromTransferSagaStepEntity)
                .toList();
    }
}
