package dev.treyer.sagapay.orchestrator.adapter.out.persistence;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.FailureReason;
import dev.treyer.sagapay.orchestrator.domain.OutboxRow;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class OutboxPersistenceAdapterTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.5Z");
    private static final Transfer TRANSFER = new Transfer(
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000004"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005"),
            UUID.fromString("0a1b2c3d-0000-4000-8000-000000000006"),
            new BigDecimal("25.0000"),
            "EUR",
            null,
            AT);
    private static final String COMMON_FIELDS = "\"transferId\":\"0a1b2c3d-0000-4000-8000-000000000001\","
            + "\"senderId\":\"0a1b2c3d-0000-4000-8000-000000000003\","
            + "\"recipientId\":\"0a1b2c3d-0000-4000-8000-000000000005\","
            + "\"amount\":\"25.0000\",\"currency\":\"EUR\"";

    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final OutboxPersistenceAdapter adapter =
            new OutboxPersistenceAdapter(repository, JsonMapper.builder().build());

    static Stream<Arguments> events() {
        return Stream.of(
                Arguments.argumentSet(
                        "TransferInitiated",
                        new OutgoingTransferEvent.TransferInitiated(TRANSFER, AT),
                        "TransferInitiated",
                        "{" + COMMON_FIELDS + ",\"eventType\":\"TransferInitiated\"}"),
                Arguments.argumentSet(
                        "FundsReserved",
                        new OutgoingTransferEvent.FundsReserved(TRANSFER, AT),
                        "FundsReserved",
                        "{" + COMMON_FIELDS + ",\"eventType\":\"FundsReserved\"}"),
                Arguments.argumentSet(
                        "TransferPosted",
                        new OutgoingTransferEvent.TransferPosted(TRANSFER, AT),
                        "TransferPosted",
                        "{" + COMMON_FIELDS + ",\"eventType\":\"TransferPosted\"}"),
                Arguments.argumentSet(
                        "TransferBlocked",
                        new OutgoingTransferEvent.TransferBlocked(
                                TRANSFER, Instant.parse("2026-12-01T10:02:00.123400Z"), AT),
                        "TransferBlocked",
                        "{" + COMMON_FIELDS
                                + ",\"eventType\":\"TransferBlocked\",\"confirmationDeadline\":\"2026-12-01T10:02:00.123400Z\"}"),
                Arguments.argumentSet(
                        "TransferFailed",
                        new OutgoingTransferEvent.TransferFailed(TRANSFER, FailureReason.VERIFICATION_EXPIRED, AT),
                        "TransferFailed",
                        "{" + COMMON_FIELDS
                                + ",\"eventType\":\"TransferFailed\",\"reason\":\"VERIFICATION_EXPIRED\"}"));
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("An event is written as one outbox row of the transfer, keyed by its sender, with its payload")
    void anEventIsWrittenAsOneRow(OutgoingTransferEvent event, String eventType, String payload) {
        adapter.save(event);

        ArgumentCaptor<OutboxRow> saved = ArgumentCaptor.forClass(OutboxRow.class);
        verify(repository).save(saved.capture());
        OutboxRow row = saved.getValue();
        // The id is drawn at random: only its presence is checked.
        assertThat(row.getId()).isNotNull();
        assertThat(row)
                .extracting(
                        OutboxRow::getAggregateType,
                        OutboxRow::getAggregateId,
                        OutboxRow::getPartitionKey,
                        OutboxRow::getEventType,
                        OutboxRow::getPayload,
                        OutboxRow::getHeaders,
                        OutboxRow::getCreatedAt,
                        OutboxRow::getPublishedAt)
                .containsExactly(
                        "Transfer",
                        UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001"),
                        "0a1b2c3d-0000-4000-8000-000000000003",
                        eventType,
                        payload,
                        "{}",
                        AT,
                        null);
    }
}
