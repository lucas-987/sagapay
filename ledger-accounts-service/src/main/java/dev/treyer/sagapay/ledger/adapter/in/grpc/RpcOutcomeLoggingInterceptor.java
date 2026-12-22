package dev.treyer.sagapay.ledger.adapter.in.grpc;

import io.grpc.ForwardingServerCall.SimpleForwardingServerCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.opentelemetry.semconv.ErrorAttributes;
import net.logstash.logback.argument.StructuredArgument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenErrorCodes;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Writes the one line of a call whose outcome an operator has to see: ERROR for a call closed
 * {@code INTERNAL} with a cause, WARN for a call refused for its token, without the token or
 * anything it claims. It sits outside the exception handling, whose status and cause it reads (see
 * {@link LedgerGrpcExceptionAdvice}), and inside the observation, so the line carries the call's
 * trace (see {@link GrpcServerInterceptorConfig}).
 */
@Component
@GlobalServerInterceptor
@Order(GrpcServerInterceptorConfig.OUTCOME_LOGGING_ORDER)
class RpcOutcomeLoggingInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RpcOutcomeLoggingInterceptor.class);

    private static final String UNEXPECTED_FAILURE_MESSAGE = "rpc failed unexpectedly";
    private static final String UNAUTHENTICATED_MESSAGE = "rpc refused, no valid service token";
    private static final String PERMISSION_DENIED_MESSAGE = "rpc refused, token lacks the required access";
    private static final String GRPC_STATUS_CODE_LOG_FIELD = "rpc.grpc.status_code";
    private static final String RPC_SERVICE_LOG_FIELD = "rpc.service";
    private static final String RPC_METHOD_LOG_FIELD = "rpc.method";

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        return next.startCall(
                new SimpleForwardingServerCall<>(call) {
                    @Override
                    public void close(Status status, Metadata trailers) {
                        logOutcome(call.getMethodDescriptor(), status);
                        super.close(status, trailers);
                    }
                },
                headers);
    }

    private static void logOutcome(MethodDescriptor<?, ?> method, Status status) {
        switch (status.getCode()) {
            case INTERNAL -> logUnexpectedFailure(method, status.getCause());
            case UNAUTHENTICATED -> logRefusal(UNAUTHENTICATED_MESSAGE, method, status);
            case PERMISSION_DENIED -> logRefusal(PERMISSION_DENIED_MESSAGE, method, status);
            default -> {
                // Every other outcome is an answer the caller reads in the status.
            }
        }
    }

    private static void logUnexpectedFailure(MethodDescriptor<?, ?> method, Throwable cause) {
        if (cause != null) {
            List<Object> arguments = new ArrayList<>(getRpcFields(method));
            arguments.add(cause);
            log.error(UNEXPECTED_FAILURE_MESSAGE, arguments.toArray());
        }
    }

    private static void logRefusal(String message, MethodDescriptor<?, ?> method, Status status) {
        List<StructuredArgument> fields = getRpcFields(method);
        fields.add(kv(GRPC_STATUS_CODE_LOG_FIELD, status.getCode().value()));
        if (status.getCause() instanceof OAuth2AuthenticationException tokenFailure) {
            fields.add(kv(
                    ErrorAttributes.ERROR_TYPE.getKey(), tokenFailure.getError().getErrorCode()));
        } else if (status.getCause() instanceof BadCredentialsException) {
            // A missing or empty token is refused before anything reads it as a bearer token.
            fields.add(kv(ErrorAttributes.ERROR_TYPE.getKey(), BearerTokenErrorCodes.INVALID_TOKEN));
        }
        log.warn(message, fields.toArray());
    }

    private static List<StructuredArgument> getRpcFields(MethodDescriptor<?, ?> method) {
        List<StructuredArgument> fields = new ArrayList<>();
        fields.add(kv(RPC_SERVICE_LOG_FIELD, MethodDescriptor.extractFullServiceName(method.getFullMethodName())));
        fields.add(kv(RPC_METHOD_LOG_FIELD, method.getBareMethodName()));
        return fields;
    }
}
