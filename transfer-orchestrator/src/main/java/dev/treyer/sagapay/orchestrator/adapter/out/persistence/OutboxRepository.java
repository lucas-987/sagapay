package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface OutboxRepository extends JpaRepository<OutboxRow, UUID> {}
