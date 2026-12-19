package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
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
    private final OutgoingTransferEventPostgresAdapter adapter = new OutgoingTransferEventPostgresAdapter(
            repository, JsonMapper.builder().build(), tracer);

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

        assertThat(savedRow().getHeaders())
                .isEqualTo("{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-" + flags + "\"}");
    }

    @Test
    @DisplayName("An event written outside any span stores no trace")
    void anEventWrittenOutsideAnySpanStoresNoTrace() {
        when(tracer.currentSpan()).thenReturn(null);

        adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        assertThat(savedRow().getHeaders()).isEqualTo("{}");
    }

    @Test
    @DisplayName("An event written under a tracer that records nothing stores no trace")
    void anEventWrittenUnderATracerThatRecordsNothingStoresNoTrace() {
        when(tracer.currentSpan()).thenReturn(Span.NOOP);

        adapter.enqueue(new OutgoingTransferEvent.FundsReserved(TRANSFER, AT));

        assertThat(savedRow().getHeaders()).isEqualTo("{}");
    }

    private TransferEventOutboxRow savedRow() {
        ArgumentCaptor<TransferEventOutboxRow> saved = ArgumentCaptor.forClass(TransferEventOutboxRow.class);
        verify(repository).save(saved.capture());
        return saved.getValue();
    }
}
