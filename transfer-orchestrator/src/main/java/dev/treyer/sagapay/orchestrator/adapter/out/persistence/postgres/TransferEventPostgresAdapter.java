package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventPublishingPort;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class TransferEventPostgresAdapter implements TransferEventPublishingPort {

    private final OutboxJpaRepository repository;
    private final JsonMapper jsonMapper;

    TransferEventPostgresAdapter(OutboxJpaRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void enqueue(OutgoingTransferEvent event) {
        repository.save(OutboxRow.fromOutgoingTransferEvent(event, jsonMapper));
    }
}
