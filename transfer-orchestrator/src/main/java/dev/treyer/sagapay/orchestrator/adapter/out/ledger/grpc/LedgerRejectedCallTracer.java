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

    private static final String RPC_SERVICE_SPAN_TAG = "rpc.service";
    private static final String RPC_METHOD_SPAN_TAG = "rpc.method";
    private static final String RPC_TYPE_SPAN_TAG = "rpc.type";
    private static final String CIRCUIT_BREAKER_REJECTED_SPAN_TAG = "circuit_breaker.rejected";

    private final Tracer tracer;

    LedgerRejectedCallTracer(Tracer tracer) {
        this.tracer = tracer;
    }

    public void traceRejectedCall(MethodDescriptor<?, ?> method, CallNotPermittedException rejection) {
        tracer.spanBuilder()
                .name(method.getFullMethodName())
                .kind(Span.Kind.CLIENT)
                .tag(RPC_SERVICE_SPAN_TAG, MethodDescriptor.extractFullServiceName(method.getFullMethodName()))
                .tag(RPC_METHOD_SPAN_TAG, method.getBareMethodName())
                .tag(RPC_TYPE_SPAN_TAG, method.getType().name())
                .tag(CIRCUIT_BREAKER_REJECTED_SPAN_TAG, true)
                .error(rejection)
                .start()
                .end();
    }
}
