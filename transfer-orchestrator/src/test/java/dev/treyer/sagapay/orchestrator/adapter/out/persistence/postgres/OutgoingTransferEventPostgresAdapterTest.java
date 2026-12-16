package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class OutgoingTransferEventPostgresAdapterTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.5Z");
    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final Transfer TRANSFER = new Transfer(
            TRANSFER_ID,
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000004"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000006"),
            new BigDecimal("25.0000"),
            "EUR",
            null,
            AT);

    private final TransferEventOutboxJpaRepository repository = mock(TransferEventOutboxJpaRepository.class);
    private final OutgoingTransferEventPostgresAdapter adapter = new OutgoingTransferEventPostgresAdapter(
            repository, JsonMapper.builder().build());

    @Test
    @DisplayName("An event is saved as the outbox row built from it")
    void anEventIsSavedAsTheRowBuiltFromIt() {
        adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        ArgumentCaptor<TransferEventOutboxRow> saved = ArgumentCaptor.forClass(TransferEventOutboxRow.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue())
                .extracting(
                        TransferEventOutboxRow::getAggregateId,
                        TransferEventOutboxRow::getEventType,
                        TransferEventOutboxRow::getCreatedAt)
                .containsExactly(TRANSFER_ID, "FundsReserved", AT);
    }
}
