package dev.treyer.sagapay.ledger.adapter.in.grpc;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.grpc.server.exception.CompositeGrpcExceptionHandler;
import org.springframework.grpc.server.exception.GrpcExceptionHandler;
import org.springframework.grpc.server.exception.GrpcExceptionHandlerInterceptor;

import java.util.List;

/**
 * Orders the global interceptors of the gRPC server, from the outside in: the observation Spring
 * Boot configures (order 0) opens the call's span, the unexpected-failure line is written, then
 * Spring gRPC turns an exception into a status. Spring gRPC's own exception handler comes first of
 * all, outside the observation, where the status it sets reaches neither the span nor the trace of
 * the log line: this one replaces it, inside the observation.
 */
@Configuration
class GrpcServerInterceptorConfig {

    static final int UNEXPECTED_FAILURE_LOGGING_ORDER = 10;

    static final int EXCEPTION_HANDLER_ORDER = 20;

    @Bean
    @GlobalServerInterceptor
    @Order(EXCEPTION_HANDLER_ORDER)
    GrpcExceptionHandlerInterceptor grpcExceptionHandlerInterceptor(List<GrpcExceptionHandler> handlers) {
        return new GrpcExceptionHandlerInterceptor(
                new CompositeGrpcExceptionHandler(handlers.toArray(GrpcExceptionHandler[]::new)));
    }
}
