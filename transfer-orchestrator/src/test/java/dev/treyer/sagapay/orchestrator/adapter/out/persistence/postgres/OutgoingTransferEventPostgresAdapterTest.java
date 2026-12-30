package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.config.OutboxProperties;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
    private final Tracer tracer = mock(Tracer.class);
    private final AvroEventEncoder encoder = mock(AvroEventEncoder.class);
    private final OutgoingTransferEventPostgresAdapter adapter =
            new OutgoingTransferEventPostgresAdapter(repository, encoder, tracer, new OutboxProperties(500, 100, 3));

    @BeforeEach
    void encodeInThreeBytes() {
        when(encoder.encode(any())).thenReturn(new byte[] {0, 1, 2});
    }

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
                        TransferEventOutboxRow::getPayload,
                        TransferEventOutboxRow::getCreatedAt)
                .containsExactly(TRANSFER_ID, "FundsReserved.v1", new byte[] {0, 1, 2}, AT);
    }

    @Test
    @DisplayName("An event of exactly the size limit is stored")
    void anEventOfExactlyTheLimitIsSaved() {
        AvroEventEncoder encoderOfTheLimit = mock(AvroEventEncoder.class);
        when(encoderOfTheLimit.encode(any())).thenReturn(new byte[] {0, 1, 2, 3, 4});

        new OutgoingTransferEventPostgresAdapter(
                        repository, encoderOfTheLimit, tracer, new OutboxProperties(500, 100, 5))
                .enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        ArgumentCaptor<TransferEventOutboxRow> saved = ArgumentCaptor.forClass(TransferEventOutboxRow.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getPayload()).containsExactly(0, 1, 2, 3, 4);
    }

    @Test
    @DisplayName("An event over the size limit is refused and not saved")
    void anEventOverTheLimitIsNotSaved() {
        when(encoder.encode(any())).thenReturn(new byte[] {0, 1, 2, 3});

        assertThatThrownBy(() -> adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT)))
                .isInstanceOf(TransferEventPayloadTooLargeException.class)
                .hasMessage("FundsReserved.v1 is 4 bytes long, over the limit of 3");

        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("An event that cannot be encoded is not saved")
    void anEventThatCannotBeEncodedIsNotSaved() {
        when(encoder.encode(any())).thenThrow(new NullPointerException("null value for field currency"));

        assertThatThrownBy(() -> adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT)))
                .isInstanceOf(NullPointerException.class);

        verify(repository, never()).save(any());
    }

    @ParameterizedTest(name = "sampled={0}")
    @CsvSource({"true,01", "false,00", "null,00"})
    @DisplayName("An event written in a span stores the trace of that span, with the sampled flag")
    void anEventWrittenInASpanStoresItsTrace(String sampled, String flags) {
        Span span = mock(Span.class);
        TraceContext context = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");
        when(context.spanId()).thenReturn("00f067aa0ba902b7");
        when(context.sampled()).thenReturn("null".equals(sampled) ? null : Boolean.valueOf(sampled));

        adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        assertThat(savedRow().getTraceparent())
                .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-" + flags);
    }

    @Test
    @DisplayName("An event written outside any span stores no trace")
    void anEventWrittenOutsideAnySpanStoresNoTrace() {
        when(tracer.currentSpan()).thenReturn(null);

        adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        assertThat(savedRow().getTraceparent()).isNull();
    }

    @Test
    @DisplayName("An event written under a tracer that records nothing stores no trace")
    void anEventWrittenUnderATracerThatRecordsNothingStoresNoTrace() {
        when(tracer.currentSpan()).thenReturn(Span.NOOP);

        adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        assertThat(savedRow().getTraceparent()).isNull();
    }

    private TransferEventOutboxRow savedRow() {
        ArgumentCaptor<TransferEventOutboxRow> saved = ArgumentCaptor.forClass(TransferEventOutboxRow.class);
        verify(repository).save(saved.capture());
        return saved.getValue();
    }
}
