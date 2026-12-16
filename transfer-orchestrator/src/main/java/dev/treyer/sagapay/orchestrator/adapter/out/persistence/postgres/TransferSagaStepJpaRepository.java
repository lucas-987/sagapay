package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

interface TransferSagaStepJpaRepository extends JpaRepository<TransferSagaStepEntity, Long> {

    List<TransferSagaStepEntity> findByTransferIdOrderByAtAscIdAsc(UUID transferId);
}
