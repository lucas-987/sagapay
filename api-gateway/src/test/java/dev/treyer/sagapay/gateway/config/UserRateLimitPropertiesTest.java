package dev.treyer.sagapay.gateway.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class UserRateLimitPropertiesTest {

    private static final Duration TIMEOUT = Duration.ofMillis(100);

    @ParameterizedTest(name = "{0} a second with a burst of {1}")
    @CsvSource({
        "0, 10, gateway.user-limit.money-sending.requests-per-second must be positive",
        "5, 0, gateway.user-limit.money-sending.burst must be at least half of requests-per-second",
        "5, 2, gateway.user-limit.money-sending.burst must be at least half of requests-per-second",
        "1, 0, gateway.user-limit.money-sending.burst must be at least half of requests-per-second"
    })
    void aLimitThatWouldNotBeCountedFailsTheStart(int requestsPerSecond, int burst, String message) {
        var valid = new UserRateLimitProperties.Limit(20, 40);
        var invalid = new UserRateLimitProperties.Limit(requestsPerSecond, burst);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new UserRateLimitProperties(invalid, valid, TIMEOUT))
                .withMessage(message);
    }

    @Test
    void theSettingAtFaultIsNamed() {
        var valid = new UserRateLimitProperties.Limit(5, 10);
        var invalid = new UserRateLimitProperties.Limit(-1, 40);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new UserRateLimitProperties(valid, invalid, TIMEOUT))
                .withMessage("gateway.user-limit.other-requests.requests-per-second must be positive");
    }

    @Test
    void theSmallestBurstAcceptedIsHalfTheRateRoundedUp() {
        var smallest = new UserRateLimitProperties.Limit(5, 3);

        assertThat(new UserRateLimitProperties(smallest, smallest, TIMEOUT).moneySending())
                .isEqualTo(smallest);
    }

    @ParameterizedTest(name = "{0} ms")
    @ValueSource(ints = {0, -1})
    void aTimeoutThatLeavesNoTimeToCountFailsTheStart(int millis) {
        var limit = new UserRateLimitProperties.Limit(5, 10);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new UserRateLimitProperties(limit, limit, Duration.ofMillis(millis)))
                .withMessage("gateway.user-limit.timeout must be positive");
    }
}
