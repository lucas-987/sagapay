package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import dev.treyer.sagapay.orchestrator.application.port.out.OutboxPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutboxRelayPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.OutboxRow;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

@Component
class OutboxPersistenceAdapter implements OutboxPort, OutboxRelayPort {

    // Each service has its own database, so this only has to differ from its other advisory locks.
    private static final long PUBLISHER_LOCK = 1;

    private static final String TRANSFER_AGGREGATE = "Transfer";

    private final OutboxRepository repository;
    private final JsonMapper jsonMapper;

    OutboxPersistenceAdapter(OutboxRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void save(OutgoingTransferEvent event) {
        TransferEventPayload payload = TransferEventPayload.fromOutgoingTransferEvent(event);
        repository.save(new OutboxRow(
                UUID.randomUUID(),
                TRANSFER_AGGREGATE,
                payload.transferId(),
                payload.senderId().toString(),
                payload.eventType(),
                jsonMapper.writeValueAsString(payload),
                null,
                event.occurredAt()));
    }

    @Override
    public boolean tryLockPublisher() {
        return repository.tryAdvisoryTransactionLock(PUBLISHER_LOCK);
    }

    @Override
    public List<OutboxRow> findPublishable(int limit) {
        return repository.findPublishable(limit);
    }

    @Override
    public void markPublished(UUID id) {
        repository.markPublished(id);
    }

    @Override
    public void quarantine(String partitionKey, UUID outboxId, String reason) {
        repository.quarantine(partitionKey, outboxId, reason);
    }

    @Override
    public double oldestPublishableAgeSeconds() {
        return repository.oldestPublishableAgeSeconds();
    }

    @Override
    public long countQuarantinedKeys() {
        return repository.countQuarantinedKeys();
    }
}
