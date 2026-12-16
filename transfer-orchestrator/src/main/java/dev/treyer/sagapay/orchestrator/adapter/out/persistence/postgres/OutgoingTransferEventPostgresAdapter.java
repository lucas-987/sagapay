package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class OutgoingTransferEventPostgresAdapter implements OutgoingTransferEventPublishingPort {

    private final TransferEventOutboxJpaRepository repository;
    private final JsonMapper jsonMapper;

    OutgoingTransferEventPostgresAdapter(TransferEventOutboxJpaRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void enqueue(OutgoingTransferEvent event) {
        repository.save(TransferEventOutboxRow.fromOutgoingTransferEvent(event, jsonMapper));
    }
}
