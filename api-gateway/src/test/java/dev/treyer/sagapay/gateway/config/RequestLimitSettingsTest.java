package dev.treyer.sagapay.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the gateway's configuration file binds: the values of its limits before the token is
 * verified, and the variables that change them.
 */
class RequestLimitSettingsTest {

    private final ApplicationContextRunner gateway = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Settings.class);

    @Test
    void withNoSettingTheDefaultsApply() {
        gateway.run(context -> {
            assertThat(context.getBean(AddressRateLimitProperties.class))
                    .isEqualTo(new AddressRateLimitProperties(50, 100, 100_000, List.of(), List.of(), 60_000));
            assertThat(context.getBean(KeySetProperties.class)).isEqualTo(new KeySetProperties(10_000, 5_000));
        });
    }

    @Test
    void eachVariableChangesItsSetting() {
        gateway.withPropertyValues(
                        "GATEWAY_ADDRESS_REQUESTS_PER_SECOND=7",
                        "GATEWAY_ADDRESS_BURST=9",
                        "GATEWAY_TRUSTED_PROXIES=10.0.0.0/8,192.0.2.1",
                        "GATEWAY_EXEMPT_ADDRESSES=198.51.100.0/24,203.0.113.5",
                        "GATEWAY_ADDRESS_REFUSAL_LOG_INTERVAL_MS=15",
                        "GATEWAY_KEY_SET_MIN_READ_INTERVAL_MS=11",
                        "GATEWAY_KEY_SET_READ_TIMEOUT_MS=13")
                .run(context -> {
                    assertThat(context.getBean(AddressRateLimitProperties.class))
                            .isEqualTo(new AddressRateLimitProperties(
                                    7,
                                    9,
                                    100_000,
                                    List.of("10.0.0.0/8", "192.0.2.1"),
                                    List.of("198.51.100.0/24", "203.0.113.5"),
                                    15));
                    assertThat(context.getBean(KeySetProperties.class)).isEqualTo(new KeySetProperties(11, 13));
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AddressRateLimitProperties.class, KeySetProperties.class})
    static class Settings {}
}
