package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

interface SagaStepRepository extends JpaRepository<SagaStepEntity, Long> {

    List<SagaStepEntity> findByTransferIdOrderByAtAscIdAsc(UUID transferId);
}
