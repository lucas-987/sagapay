package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerRejectedCallTracerTest {

    private static final CallNotPermittedException REJECTION =
            CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("ledger"));

    private final RecordingSpanProcessor spans = new RecordingSpanProcessor();
    private Tracer tracer;
    private LedgerRejectedCallTracer rejectedCalls;

    @BeforeEach
    void tracerRecordingItsSpans() {
        SdkTracerProvider provider =
                SdkTracerProvider.builder().addSpanProcessor(spans).build();
        tracer = new OtelTracer(provider.get("test"), new OtelCurrentTraceContext(), event -> {});
        rejectedCalls = new LedgerRejectedCallTracer(tracer);
    }

    @Test
    @DisplayName(
            "A rejected call is a failed client span named after the call, with its fully qualified method and type, "
                    + "marked as rejected, with no gRPC status code")
    void aRejectedCallIsAFailedClientSpanNamedAfterTheCall() {
        rejectedCalls.traceRejectedCall(LedgerServiceGrpc.getReserveFundsMethod(), REJECTION);

        assertThat(spans.endedSpans()).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("sagapay.ledger.v1.LedgerService/ReserveFunds");
            assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT);
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.getAttributes().asMap())
                    .isEqualTo(Map.of(
                            AttributeKey.stringKey("rpc.method"), "sagapay.ledger.v1.LedgerService/ReserveFunds",
                            AttributeKey.stringKey("rpc.type"), "UNARY",
                            AttributeKey.booleanKey("circuit_breaker.rejected"), true));
            assertThat(span.getEvents())
                    .filteredOn(event -> event.getName().equals("exception"))
                    .singleElement()
                    .satisfies(event -> assertThat(event.getAttributes().get(AttributeKey.stringKey("exception.type")))
                            .isEqualTo(CallNotPermittedException.class.getName()));
        });
    }

    @Test
    @DisplayName("A rejected call is a child of the span that made it")
    void aRejectedCallIsAChildOfTheCurrentSpan() {
        Span request = tracer.nextSpan().name("request").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(request)) {
            rejectedCalls.traceRejectedCall(LedgerServiceGrpc.getReleaseReservationMethod(), REJECTION);
        }
        request.end();

        SpanData rejected = spans.endedSpans().getFirst();
        assertThat(rejected.getName()).isEqualTo("sagapay.ledger.v1.LedgerService/ReleaseReservation");
        assertThat(rejected.getTraceId()).isEqualTo(request.context().traceId());
        assertThat(rejected.getParentSpanId()).isEqualTo(request.context().spanId());
    }
}
