package dev.treyer.sagapay.common.secrets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequiresSecretsTest {

    @Configuration(proxyBeanMethods = false)
    @RequiresSecrets({"DATABASE_PASSWORD", "scraper.password"})
    static class TwoSecretsConfig {}

    @Test
    void theContextStartsWhenEverySecretHasAValue() {
        assertThatCode(() -> start(Map.of("DATABASE_PASSWORD", "one", "scraper.password", "two")))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "\"{0}\" is no value")
    @ValueSource(strings = {"", " ", "\n"})
    void aBlankSecretStopsTheStart(String blank) {
        assertThatThrownBy(() -> start(Map.of("DATABASE_PASSWORD", blank, "scraper.password", "two")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("missing or empty secrets: DATABASE_PASSWORD");
    }

    @Test
    void everyMissingSecretIsNamed() {
        assertThatThrownBy(() -> start(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("missing or empty secrets: DATABASE_PASSWORD, scraper.password");
    }

    /** The process environment is left out: the machine running the test may set a secret. */
    private static void start(Map<String, String> properties) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("secrets", new HashMap<>(properties)));
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(environment);
            context.register(TwoSecretsConfig.class);
            context.refresh();
        }
    }
}
