package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import dev.treyer.sagapay.orchestrator.config.OutboxProperties;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The sampled flag of the published header is the one of the span the tracer creates, so the
 * service's own sampler decides it whatever flag the stored trace carried.
 */
class TransferEventOutboxRelayJobTraceparentTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";
    private static final String CHILD_SPAN_ID = "b7ad6b7169203331";

    private final TransferEventOutboxTable outbox = mock(TransferEventOutboxTable.class);

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

    private final Tracer tracer = mock(Tracer.class);
    private final Span span = mock(Span.class);
    private final TraceContext context = mock(TraceContext.class);

    private final TransferEventOutboxRelayJob relay = new TransferEventOutboxRelayJob(
            outbox, kafka, tracer, new OutboxProperties(500, 100, 1), "payments.transfers");

    @ParameterizedTest(name = "stored flags {0}, child span sampled={1}")
    @CsvSource({"01,true,01", "00,false,00", "00,true,01", "01,false,00"})
    void theSampledFlagOfTheHeaderIsTheOneOfTheChildSpan(
            String storedFlags, boolean childSampled, String publishedFlags) {
        TraceContext parent = mock(TraceContext.class);
        TraceContext.Builder parentBuilder = mock(TraceContext.Builder.class);
        Span.Builder spanBuilder = mock(Span.Builder.class);
        when(tracer.traceContextBuilder()).thenReturn(parentBuilder);
        when(parentBuilder.traceId(TRACE_ID)).thenReturn(parentBuilder);
        when(parentBuilder.spanId(SPAN_ID)).thenReturn(parentBuilder);
        when(parentBuilder.sampled("01".equals(storedFlags))).thenReturn(parentBuilder);
        when(parentBuilder.build()).thenReturn(parent);
        when(tracer.spanBuilder()).thenReturn(spanBuilder);
        when(spanBuilder.setParent(parent)).thenReturn(spanBuilder);
        when(spanBuilder.name("outbox-publish")).thenReturn(spanBuilder);
        when(spanBuilder.start()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn(TRACE_ID);
        when(context.spanId()).thenReturn(CHILD_SPAN_ID);
        when(context.sampled()).thenReturn(childSampled);
        when(outbox.tryLockPublisher()).thenReturn(true);
        when(outbox.listPublishable(100))
                .thenReturn(List.of(new PublishableEvent(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "key-1",
                        "TransferInitiated.v1",
                        new byte[0],
                        "00-" + TRACE_ID + "-" + SPAN_ID + "-" + storedFlags,
                        Instant.EPOCH)));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        relay.drain();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        assertThat(new String(
                        sent.getValue().headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
                .isEqualTo("00-" + TRACE_ID + "-" + CHILD_SPAN_ID + "-" + publishedFlags);
    }
}
