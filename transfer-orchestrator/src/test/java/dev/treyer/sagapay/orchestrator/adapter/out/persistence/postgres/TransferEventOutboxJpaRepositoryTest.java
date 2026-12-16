package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class TransferEventOutboxJpaRepositoryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

    @Autowired
    private TransferEventOutboxJpaRepository outbox;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void aRowRoundTripsItsJsonbPayloadAndStaysUnpublished() {
        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                null,
                AT);
        TransferEventOutboxRow saved = outbox.saveAndFlush(TransferEventOutboxRow.fromOutgoingTransferEvent(
                new OutgoingTransferEvent.TransferInitiated(transfer, AT), JSON));
        entityManager.clear();

        TransferEventOutboxRow found = outbox.findById(saved.getId()).orElseThrow();

        assertThat(JSON.readTree(found.getPayload()).get("transferId").asString())
                .isEqualTo(transfer.getId().toString());
        assertThat(found.getAggregateId()).isEqualTo(transfer.getId());
        assertThat(entityManager
                        .getEntityManager()
                        .createNativeQuery("select published_at from outbox where id = ?1")
                        .setParameter(1, saved.getId())
                        .getSingleResult())
                .isNull();
    }
}
