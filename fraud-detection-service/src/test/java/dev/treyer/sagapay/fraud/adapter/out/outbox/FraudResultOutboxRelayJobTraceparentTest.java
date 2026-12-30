package dev.treyer.sagapay.fraud.adapter.out.outbox;

import dev.treyer.sagapay.fraud.config.OutboxProperties;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FraudResultOutboxRelayJobTraceparentTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    private final FraudResultOutboxTable outbox = mock(FraudResultOutboxTable.class);

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

    private final Tracer tracer = mock(Tracer.class);
    private final Span span = mock(Span.class);
    private final TraceContext context = mock(TraceContext.class);

    private final FraudResultOutboxRelayJob relay = new FraudResultOutboxRelayJob(
            outbox, kafka, tracer, new OutboxProperties(500, 100, 65536), "payments.fraud.results");

    private void oneRowToPublish() {
        when(tracer.nextSpan()).thenReturn(span);
        when(span.name("outbox-publish")).thenReturn(span);
        when(span.start()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn(TRACE_ID);
        when(context.spanId()).thenReturn(SPAN_ID);
        when(outbox.tryLockPublisher()).thenReturn(true);
        when(outbox.listPublishable(100))
                .thenReturn(List.of(new PublishableEvent(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "TransferCleared.v1",
                        new byte[] {1},
                        null,
                        Instant.EPOCH)));
    }

    @ParameterizedTest(name = "sampled={0}")
    @CsvSource({"true,01", "false,00", "null,00"})
    void theTraceparentHeaderCarriesTheTraceIdTheSpanIdAndTheSampledFlagOfTheSpan(String sampled, String flags) {
        oneRowToPublish();
        when(context.sampled()).thenReturn("null".equals(sampled) ? null : Boolean.valueOf(sampled));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        relay.drain();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        assertThat(new String(
                        sent.getValue().headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
                .isEqualTo("00-" + TRACE_ID + "-" + SPAN_ID + "-" + flags);
        verify(span).end();
    }

    @Test
    void aFailedSendMarksTheSpanAsFailedBeforeEndingIt() {
        oneRowToPublish();
        when(context.sampled()).thenReturn(true);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        relay.drain();

        ArgumentCaptor<Throwable> recorded = ArgumentCaptor.forClass(Throwable.class);
        var order = inOrder(span);
        order.verify(span).error(recorded.capture());
        order.verify(span).end();
        assertThat(recorded.getValue()).hasRootCauseMessage("broker down");
    }

    @ParameterizedTest(name = "stored sampled={0}")
    @CsvSource({"true,01", "false,00"})
    void aRowStoredInATraceIsPublishedInAChildSpanOfThatTrace(String storedSampled, String storedFlags) {
        TraceContext parent = mock(TraceContext.class);
        TraceContext.Builder parentBuilder = mock(TraceContext.Builder.class);
        Span.Builder spanBuilder = mock(Span.Builder.class);
        when(tracer.traceContextBuilder()).thenReturn(parentBuilder);
        when(parentBuilder.traceId(TRACE_ID)).thenReturn(parentBuilder);
        when(parentBuilder.spanId(SPAN_ID)).thenReturn(parentBuilder);
        when(parentBuilder.sampled(Boolean.valueOf(storedSampled))).thenReturn(parentBuilder);
        when(parentBuilder.build()).thenReturn(parent);
        when(tracer.spanBuilder()).thenReturn(spanBuilder);
        when(spanBuilder.setParent(parent)).thenReturn(spanBuilder);
        when(spanBuilder.name("outbox-publish")).thenReturn(spanBuilder);
        when(spanBuilder.start()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn(TRACE_ID);
        when(context.spanId()).thenReturn("b7ad6b7169203331");
        when(context.sampled()).thenReturn(Boolean.valueOf(storedSampled));
        when(outbox.tryLockPublisher()).thenReturn(true);
        when(outbox.listPublishable(100))
                .thenReturn(List.of(new PublishableEvent(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "TransferCleared.v1",
                        new byte[] {1},
                        "00-" + TRACE_ID + "-" + SPAN_ID + "-" + storedFlags,
                        Instant.EPOCH)));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        relay.drain();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        assertThat(new String(
                        sent.getValue().headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
                .isEqualTo("00-" + TRACE_ID + "-b7ad6b7169203331-" + storedFlags);
        verify(span).end();
        verify(tracer, never()).nextSpan();
    }

    @ParameterizedTest(name = "stored [{0}]")
    @ValueSource(strings = {"not-a-traceparent", "00-00000000000000000000000000000000-00f067aa0ba902b7-01"})
    void aRowStoredWithAnUnreadableTraceIsPublishedInANewSpan(String stored) {
        oneRowToPublish();
        when(outbox.listPublishable(100))
                .thenReturn(List.of(new PublishableEvent(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "TransferCleared.v1",
                        new byte[] {1},
                        stored,
                        Instant.EPOCH)));
        when(context.sampled()).thenReturn(true);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        relay.drain();

        verify(tracer, never()).spanBuilder();
        verify(tracer).nextSpan();
        verify(kafka).send(any(ProducerRecord.class));
    }
}
