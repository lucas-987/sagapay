package dev.treyer.sagapay.ledger.adapter.in.grpc;

import io.grpc.ForwardingServerCall.SimpleForwardingServerCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.stereotype.Component;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Writes the one ERROR line of a call closed {@code INTERNAL} with a cause (see
 * {@link LedgerGrpcExceptionAdvice}). It sits outside the exception handling, whose status it reads,
 * and inside the observation, so the line carries the call's trace (see
 * {@link GrpcServerInterceptorConfig}).
 */
@Component
@GlobalServerInterceptor
@Order(GrpcServerInterceptorConfig.UNEXPECTED_FAILURE_LOGGING_ORDER)
class UnexpectedFailureLoggingInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(UnexpectedFailureLoggingInterceptor.class);

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        return next.startCall(
                new SimpleForwardingServerCall<>(call) {
                    @Override
                    public void close(Status status, Metadata trailers) {
                        if (status.getCode() == Status.Code.INTERNAL && status.getCause() != null) {
                            MethodDescriptor<ReqT, RespT> method = call.getMethodDescriptor();
                            log.error(
                                    "rpc failed unexpectedly",
                                    kv(
                                            "rpc.service",
                                            MethodDescriptor.extractFullServiceName(method.getFullMethodName())),
                                    kv("rpc.method", method.getBareMethodName()),
                                    status.getCause());
                        }
                        super.close(status, trailers);
                    }
                },
                headers);
    }
}
