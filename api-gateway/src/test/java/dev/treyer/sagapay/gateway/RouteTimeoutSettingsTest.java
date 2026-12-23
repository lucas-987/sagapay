package dev.treyer.sagapay.gateway;

import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The two documented settings, each given a value of its own. */
@SpringBootTest(properties = {"GATEWAY_LEDGER_TIMEOUT_MS=2000", "GATEWAY_TRANSFERS_TIMEOUT_MS=3000"})
class RouteTimeoutSettingsTest {

    @Autowired
    private RouteLocator routes;

    @Autowired
    private TimeLimiterRegistry timeLimiters;

    @ParameterizedTest(name = "{0}: {1} ms")
    @CsvSource({"ledger, 2000", "transfers, 3000"})
    void eachSettingBoundsItsOwnRouteAndTimeLimiter(String route, long timeoutMs) {
        Object responseTimeout = routes.getRoutes()
                .filter(candidate -> candidate.getId().equals(route))
                .blockFirst(Duration.ofSeconds(5))
                .getMetadata()
                .get("response-timeout");

        assertThat(responseTimeout).hasToString(String.valueOf(timeoutMs));
        assertThat(timeLimiters.getConfiguration(route))
                .get()
                .extracting(config -> config.getTimeoutDuration())
                .isEqualTo(Duration.ofMillis(timeoutMs));
    }
}
