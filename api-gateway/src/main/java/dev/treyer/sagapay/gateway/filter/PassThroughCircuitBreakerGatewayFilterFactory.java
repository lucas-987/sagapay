package dev.treyer.sagapay.gateway.filter;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.reactor.timelimiter.TimeLimiterOperator;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/**
 * A circuit breaker on a route, which counts a server error of the service as a failure and still
 * passes its answer on. Spring Cloud Gateway's own {@code CircuitBreaker} filter replaces the
 * answer of a status it counts with an error of the gateway, and counts a client that does not
 * finish its upload against the service. Resilience4j is applied directly: Spring Cloud's breaker
 * factory adds a bulkhead that caps the calls in flight.
 */
@Component
public class PassThroughCircuitBreakerGatewayFilterFactory
        extends AbstractGatewayFilterFactory<PassThroughCircuitBreakerGatewayFilterFactory.Config> {

    private static final String SERVICE_UNAVAILABLE_DETAIL = "the service is unavailable, retry later";

    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final TimeLimiterRegistry timeLimiterRegistry;
    private final JsonMapper jsonMapper;

    public PassThroughCircuitBreakerGatewayFilterFactory(
            CircuitBreakerRegistry circuitBreakerRegistry,
            TimeLimiterRegistry timeLimiterRegistry,
            JsonMapper jsonMapper) {
        super(Config.class);
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.timeLimiterRegistry = timeLimiterRegistry;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of(NAME_KEY);
    }

    @Override
    public GatewayFilter apply(Config config) {
        // A name without time limiter settings is refused here rather than given the default limit. The
        // time limiter comes first, so that a refused name leaves no circuit breaker behind.
        TimeLimiter timeLimiter = timeLimiterRegistry.timeLimiter(config.name(), config.name());
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(config.name());
        return (exchange, chain) -> {
            UploadTrackingRequestDecorator request = new UploadTrackingRequestDecorator(exchange.getRequest());
            return chain.filter(exchange.mutate().request(request).build())
                    .then(Mono.defer(() -> requireNoServerError(exchange)))
                    .transformDeferred(TimeLimiterOperator.of(timeLimiter))
                    // Ignored by the breaker: the service cannot answer a request it has not received.
                    .onErrorMap(
                            failure -> request.isAwaitingRequestBody()
                                    && !(failure instanceof DownstreamServerErrorException),
                            IncompleteUploadException::new)
                    .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                    .onErrorResume(failure -> answerFailedCall(exchange, config.name(), failure));
        };
    }

    private static Mono<Void> requireNoServerError(ServerWebExchange exchange) {
        HttpStatusCode status = exchange.getResponse().getStatusCode();
        return status != null && status.is5xxServerError()
                ? Mono.error(new DownstreamServerErrorException())
                : Mono.empty();
    }

    private Mono<Void> answerFailedCall(ServerWebExchange exchange, String circuitBreakerName, Throwable failure) {
        return switch (failure) {
            // Completing lets the gateway write the service's answer.
            case DownstreamServerErrorException serverError -> Mono.empty();
            case CallNotPermittedException refused -> writeOpenCircuitProblem(exchange, circuitBreakerName);
            case IncompleteUploadException upload -> answerFailedCall(exchange, circuitBreakerName, upload.getCause());
            case TimeoutException timeout ->
                Mono.error(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, timeout.getMessage(), timeout));
            default -> Mono.error(failure);
        };
    }

    private Mono<Void> writeOpenCircuitProblem(ServerWebExchange exchange, String circuitBreakerName) {
        return ProblemResponses.writeRetryableProblem(
                exchange,
                jsonMapper,
                HttpStatus.SERVICE_UNAVAILABLE,
                AppErrorCode.SERVICE_UNAVAILABLE,
                SERVICE_UNAVAILABLE_DETAIL,
                computeOpenDuration(circuitBreakerName));
    }

    private Duration computeOpenDuration(String circuitBreakerName) {
        long openDurationMs = circuitBreakerRegistry
                .circuitBreaker(circuitBreakerName)
                .getCircuitBreakerConfig()
                .getWaitIntervalFunctionInOpenState()
                .apply(1);
        return Duration.ofMillis(openDurationMs);
    }

    /** The breaker's name, which selects its settings and tags its meters. */
    public record Config(String name) {}
}
