package dev.treyer.sagapay.gateway.filter;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;

/** The problem documents the gateway answers itself, each telling when to try again. */
final class ProblemResponses {

    private ProblemResponses() {}

    static Mono<Void> writeRetryableProblem(
            ServerWebExchange exchange,
            JsonMapper jsonMapper,
            HttpStatus status,
            AppErrorCode code,
            String detail,
            Duration retryDelay) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        // Rounded up: the header counts whole seconds.
        response.getHeaders()
                .set(
                        HttpHeaders.RETRY_AFTER,
                        String.valueOf(retryDelay.plusSeconds(1).minusNanos(1).toSeconds()));
        ApiProblemDetail problem = ApiProblemDetail.newInstance(status, code, detail);
        problem.setInstance(URI.create(exchange.getRequest().getPath().value()));
        return response.writeWith(
                Mono.fromSupplier(() -> response.bufferFactory().wrap(jsonMapper.writeValueAsBytes(problem))));
    }
}
