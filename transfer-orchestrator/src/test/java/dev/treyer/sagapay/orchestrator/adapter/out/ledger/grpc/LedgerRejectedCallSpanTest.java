package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The trace of a request shows the ledger calls the circuit breaker refuses to make. No ledger
 * runs: the target is a port nobody listens on, which is a ledger that is down.
 */
@SpringBootTest(
        properties = {
            "ledger.grpc.deadline-ms=5000",
            "spring.grpc.client.channel.ledger.target=static://localhost:1",
        })
@AutoConfigureTracing
@Import({
    TestcontainersConfiguration.class,
    FixedLedgerTokenProvider.Configuration.class,
    LedgerRejectedCallSpanTest.Recording.class
})
class LedgerRejectedCallSpanTest {

    private static final String REJECTED = "circuit_breaker.rejected";

    @TestConfiguration(proxyBeanMethods = false)
    static class Recording {

        @Bean
        RecordingSpanProcessor recordingSpanProcessor() {
            return new RecordingSpanProcessor();
        }
    }

    @Autowired
    private LedgerFundsPort ledgerFunds;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @Autowired
    private Tracer tracer;

    @Autowired
    private RecordingSpanProcessor spans;

    private CircuitBreaker ledgerBreaker;

    @BeforeEach
    void startFromAClosedBreaker() {
        ledgerBreaker = circuitBreakers.circuitBreaker("ledger");
        ledgerBreaker.reset();
    }

    @Test
    @DisplayName("With the breaker open, each ledger call leaves a rejected error span in the trace of its caller")
    void eachCallRejectedByTheOpenBreakerLeavesAnErrorSpanInTheCurrentTrace() {
        ledgerBreaker.transitionToForcedOpenState();
        Span request = tracer.nextSpan().name("request").start();

        try (Tracer.SpanInScope ignored = tracer.withSpan(request)) {
            assertThatThrownBy(() -> ledgerFunds.reserveFunds(
                            "t-1", UUID.randomUUID(), UUID.randomUUID(), Money.newInstance("1.00", "EUR")))
                    .isInstanceOf(LedgerUnavailableException.class);
            assertThatThrownBy(() -> ledgerFunds.postTransfer(
                            "t-1", UUID.randomUUID(), UUID.randomUUID(), Money.newInstance("1.00", "EUR")))
                    .isInstanceOf(LedgerUnavailableException.class);
            assertThatThrownBy(() -> ledgerFunds.releaseReservation("t-1", UUID.randomUUID()))
                    .isInstanceOf(LedgerUnavailableException.class);
        }
        request.end();

        List<SpanData> inTrace = spans.endedSpans().stream()
                .filter(span -> span.getTraceId().equals(request.context().traceId()))
                .filter(span -> !span.getName().equals("request"))
                .toList();
        assertThat(inTrace)
                .extracting(SpanData::getName)
                .containsExactlyInAnyOrder(
                        "sagapay.ledger.v1.LedgerService/ReserveFunds",
                        "sagapay.ledger.v1.LedgerService/PostTransfer",
                        "sagapay.ledger.v1.LedgerService/ReleaseReservation");
        assertThat(inTrace)
                .allSatisfy(span -> assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR));
        assertThat(inTrace)
                .extracting(SpanData::getName, span -> span.getAttributes().asMap())
                .containsExactlyInAnyOrder(
                        rejectedCall("sagapay.ledger.v1.LedgerService/ReserveFunds"),
                        rejectedCall("sagapay.ledger.v1.LedgerService/PostTransfer"),
                        rejectedCall("sagapay.ledger.v1.LedgerService/ReleaseReservation"));
    }

    private static Tuple rejectedCall(String method) {
        return tuple(
                method,
                Map.of(
                        AttributeKey.stringKey("rpc.method"),
                        method,
                        AttributeKey.stringKey("rpc.type"),
                        "UNARY",
                        AttributeKey.booleanKey(REJECTED),
                        true));
    }

    @Test
    @DisplayName("With the breaker closed, a call that fails keeps the library's span, not marked as rejected")
    void aFailingCallWithAClosedBreakerHasItsUsualSpanNotMarkedAsRejected() {
        Span request = tracer.nextSpan().name("request").start();

        try (Tracer.SpanInScope ignored = tracer.withSpan(request)) {
            assertThatThrownBy(() -> ledgerFunds.releaseReservation("t-2", UUID.randomUUID()))
                    .isInstanceOf(LedgerUnavailableException.class);
        }
        request.end();

        assertThat(ledgerBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        List<SpanData> inTrace = spans.endedSpans().stream()
                .filter(span -> span.getTraceId().equals(request.context().traceId()))
                .filter(span -> !span.getName().equals("request"))
                .toList();
        assertThat(inTrace).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("sagapay.ledger.v1.LedgerService/ReleaseReservation");
            // The span's own status is left out: the library marks it an error only when the gRPC
            // status carries a cause, which depends on how the unreachable port is reported.
            assertThat(span.getAttributes().get(AttributeKey.stringKey("grpc.status_code")))
                    .isEqualTo("UNAVAILABLE");
            // The library's own names, which the trace query of the README also has to match.
            assertThat(span.getAttributes().get(AttributeKey.stringKey("rpc.service")))
                    .isEqualTo("sagapay.ledger.v1.LedgerService");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("rpc.method")))
                    .isEqualTo("ReleaseReservation");
            assertThat(span.getAttributes().get(AttributeKey.booleanKey(REJECTED)))
                    .isNull();
        });
    }
}
