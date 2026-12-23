package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface TransferEventOutboxJpaRepository extends JpaRepository<TransferEventOutboxRow, UUID> {}
