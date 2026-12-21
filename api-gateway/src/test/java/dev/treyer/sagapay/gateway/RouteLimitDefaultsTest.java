package dev.treyer.sagapay.gateway;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** What a route gets when no setting overrides its limits. */
@SpringBootTest
class RouteLimitDefaultsTest {

    @Autowired
    private RouteLocator routes;

    @Autowired
    private TimeLimiterRegistry timeLimiters;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @ParameterizedTest
    @ValueSource(strings = {"ledger", "transfers"})
    void aRouteAndItsTimeLimiterShareOneTimeout(String route) {
        Object responseTimeout = routes.getRoutes()
                .filter(candidate -> candidate.getId().equals(route))
                .blockFirst(Duration.ofSeconds(5))
                .getMetadata()
                .get("response-timeout");

        assertThat(responseTimeout).hasToString("5000");
        assertThat(timeLimiters.getConfiguration(route))
                .get()
                .extracting(config -> config.getTimeoutDuration())
                .isEqualTo(Duration.ofSeconds(5));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ledger", "transfers"})
    void aBreakerHasItsOwnWindowAndOpenDuration(String breaker) {
        CircuitBreakerConfig config = circuitBreakers.circuitBreaker(breaker).getCircuitBreakerConfig();

        assertThat(config.getSlidingWindowSize()).isEqualTo(20);
        assertThat(config.getMinimumNumberOfCalls()).isEqualTo(10);
        assertThat(config.getFailureRateThreshold()).isEqualTo(50);
        assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(3);
        assertThat(config.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(10_000L);
    }
}
