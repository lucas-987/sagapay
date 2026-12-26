package dev.treyer.sagapay.gateway.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeySetPropertiesTest {

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void anIntervalThatWouldNotLimitTheReadsFailsTheStart(long minReadIntervalMs) {
        assertThatThrownBy(() -> new KeySetProperties(minReadIntervalMs))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("gateway.key-set.min-read-interval-ms must be positive");
    }
}
