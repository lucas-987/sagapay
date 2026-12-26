package dev.treyer.sagapay.gateway.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AddressRateLimitPropertiesTest {

    @ParameterizedTest(name = "{3}")
    @CsvSource(
            delimiter = '|',
            value = {
                "0|100|10|gateway.address-limit.requests-per-second must be between 1 and 1000000000",
                "1000000001|100|10|gateway.address-limit.requests-per-second must be between 1 and 1000000000",
                "50|0|10|gateway.address-limit.burst must be positive",
                "50|100|0|gateway.address-limit.max-tracked-addresses must be positive"
            })
    void aValueThatWouldRefuseEverythingOrBoundNothingFailsTheStart(
            int requestsPerSecond, int burst, int maxTrackedAddresses, String message) {
        assertThatThrownBy(() -> new AddressRateLimitProperties(
                        requestsPerSecond, burst, maxTrackedAddresses, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    @Test
    void theSmallestAndLargestValuesAreAccepted() {
        assertThat(new AddressRateLimitProperties(1_000_000_000, 1, 1, List.of(), List.of()).burst())
                .isEqualTo(1);
    }

    @Test
    void absentListsAreEmpty() {
        AddressRateLimitProperties properties = new AddressRateLimitProperties(50, 100, 10, null, null);

        assertThat(properties.trustedProxies()).isEmpty();
        assertThat(properties.exemptAddresses()).isEmpty();
    }
}
