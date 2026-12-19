package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.grpc.MethodDescriptor;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

/**
 * A call the open circuit breaker refuses never reaches the gRPC channel, so the channel's
 * instrumentation records nothing for it. This records the span such a call would have had, so the
 * trace of the request that made it shows the ledger call that failed. It carries no gRPC status
 * code: the ledger returned none.
 */
@Component
public class LedgerRejectedCallTracer {

    private final Tracer tracer;

    LedgerRejectedCallTracer(Tracer tracer) {
        this.tracer = tracer;
    }

    public void traceRejectedCall(MethodDescriptor<?, ?> method, CallNotPermittedException rejection) {
        tracer.spanBuilder()
                .name(method.getFullMethodName())
                .kind(Span.Kind.CLIENT)
                .tag("rpc.service", MethodDescriptor.extractFullServiceName(method.getFullMethodName()))
                .tag("rpc.method", method.getBareMethodName())
                .tag("rpc.type", method.getType().name())
                .tag("circuit_breaker.rejected", true)
                .error(rejection)
                .start()
                .end();
    }
}
