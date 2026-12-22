package dev.treyer.sagapay.gateway.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class RouteTimeoutPropertiesTest {

    @ParameterizedTest(name = "ledger {0} ms, transfers {1} ms")
    @CsvSource(
            delimiter = '|',
            value = {
                "0|5000|gateway.ledger-timeout-ms must be positive: it bounds what a user waits",
                "-1|5000|gateway.ledger-timeout-ms must be positive: it bounds what a user waits",
                "5000|0|gateway.transfers-timeout-ms must be positive: it bounds what a user waits",
                "5000|-1|gateway.transfers-timeout-ms must be positive: it bounds what a user waits"
            })
    void startupFailsOnATimeoutThatIsNotPositive(long ledger, long transfers, String message) {
        new ApplicationContextRunner()
                .withUserConfiguration(RouteTimeoutConfig.class)
                .withPropertyValues("gateway.ledger-timeout-ms=" + ledger, "gateway.transfers-timeout-ms=" + transfers)
                .run(context -> assertThat(context)
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage(message));
    }

    @Test
    void theSmallestPositiveTimeoutsStart() {
        new ApplicationContextRunner()
                .withUserConfiguration(RouteTimeoutConfig.class)
                .withPropertyValues("gateway.ledger-timeout-ms=1", "gateway.transfers-timeout-ms=1")
                .run(context -> assertThat(context.getBean(RouteTimeoutProperties.class))
                        .isEqualTo(new RouteTimeoutProperties(1, 1)));
    }
}
