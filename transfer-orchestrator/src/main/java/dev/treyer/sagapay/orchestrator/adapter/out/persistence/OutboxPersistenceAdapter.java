package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventPublishingPort;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class OutboxPersistenceAdapter implements TransferEventPublishingPort {

    private final OutboxRepository repository;
    private final JsonMapper jsonMapper;

    OutboxPersistenceAdapter(OutboxRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void enqueue(OutgoingTransferEvent event) {
        repository.save(OutboxRow.fromOutgoingTransferEvent(event, jsonMapper));
    }
}
