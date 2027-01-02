package dev.treyer.sagapay.gateway.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeySetPropertiesTest {

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void anIntervalThatWouldNotLimitTheReadsFailsTheStart(long minReadIntervalMs) {
        assertThatThrownBy(() -> new KeySetProperties(minReadIntervalMs, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("gateway.key-set.min-read-interval-ms must be positive");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void aTimeoutThatWouldFailEveryReadFailsTheStart(long readTimeoutMs) {
        assertThatThrownBy(() -> new KeySetProperties(1, readTimeoutMs))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("gateway.key-set.read-timeout-ms must be positive");
    }
}
