package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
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
import java.util.Optional;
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
                new OutgoingTransferEvent.TransferInitiated(transfer, AT), JSON, Optional.empty()));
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

    private String storedTraceparent(Optional<Traceparent> traceparent) {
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
                new OutgoingTransferEvent.TransferInitiated(transfer, AT), JSON, traceparent));
        entityManager.clear();
        return (String) entityManager
                .getEntityManager()
                .createNativeQuery("select headers ->> 'traceparent' from outbox where id = ?1")
                .setParameter(1, saved.getId())
                .getSingleResult();
    }

    @Test
    void aRowStoresTheTraceparentOfItsEventInItsJsonbHeaders() {
        assertThat(storedTraceparent(Optional.of(
                        Traceparent.newInstance("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7", true))))
                .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    @Test
    void aRowWrittenOutsideAnyTraceStoresNoTraceparent() {
        assertThat(storedTraceparent(Optional.empty())).isNull();
    }
}
