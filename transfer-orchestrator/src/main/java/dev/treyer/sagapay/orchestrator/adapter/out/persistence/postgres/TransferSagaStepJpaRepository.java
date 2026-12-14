package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

interface TransferSagaStepJpaRepository extends JpaRepository<TransferSagaStepEntity, Long> {

    @Query("select s from TransferSagaStepEntity s where s.transferId = :transferId order by s.at, s.id")
    List<TransferSagaStepEntity> listStepsOfTransfer(@Param("transferId") UUID transferId);
}
