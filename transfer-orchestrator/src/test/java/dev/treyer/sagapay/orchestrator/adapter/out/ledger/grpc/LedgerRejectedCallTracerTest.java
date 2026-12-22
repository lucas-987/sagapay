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
    @DisplayName("A rejected call is a failed client span named and attributed like the call that would have gone out")
    void aRejectedCallIsAFailedClientSpanOfTheSameCall() {
        rejectedCalls.traceRejectedCall(LedgerServiceGrpc.getReserveFundsMethod(), REJECTION);

        assertThat(spans.endedSpans()).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("sagapay.ledger.v1.LedgerService/ReserveFunds");
            assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT);
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(attribute(span, "rpc.service")).isEqualTo("sagapay.ledger.v1.LedgerService");
            assertThat(attribute(span, "rpc.method")).isEqualTo("ReserveFunds");
            assertThat(attribute(span, "rpc.type")).isEqualTo("UNARY");
            assertThat(span.getEvents())
                    .filteredOn(event -> event.getName().equals("exception"))
                    .singleElement()
                    .satisfies(event -> assertThat(event.getAttributes().get(AttributeKey.stringKey("exception.type")))
                            .isEqualTo(CallNotPermittedException.class.getName()));
        });
    }

    @Test
    @DisplayName("A rejected call is marked as rejected by the circuit breaker and has no gRPC status code")
    void aRejectedCallIsMarkedAndHasNoGrpcStatusCode() {
        rejectedCalls.traceRejectedCall(LedgerServiceGrpc.getPostTransferMethod(), REJECTION);

        assertThat(spans.endedSpans()).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("sagapay.ledger.v1.LedgerService/PostTransfer");
            assertThat(span.getAttributes().get(AttributeKey.booleanKey("circuit_breaker.rejected")))
                    .isTrue();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("grpc.status_code")))
                    .isNull();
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

    private static String attribute(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }
}
