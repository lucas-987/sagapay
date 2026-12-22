package dev.treyer.sagapay.orchestrator.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScraperPropertiesTest {

    @ParameterizedTest(name = "password \"{0}\"")
    @NullSource
    @ValueSource(strings = {"", " "})
    void aMissingOrBlankPasswordIsRefused(String password) {
        assertThatThrownBy(() -> new ScraperProperties("scraper", password))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("scraper.password must be set: the metrics need a credential");
    }

    @ParameterizedTest(name = "username \"{0}\"")
    @NullSource
    @ValueSource(strings = {"", " "})
    void aMissingOrBlankUsernameIsRefused(String username) {
        assertThatThrownBy(() -> new ScraperProperties(username, "s3cret"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("scraper.username must be set: the scraper needs a name");
    }

    @Test
    void theUsernameDefaultsToScraper() {
        var source = new MapConfigurationPropertySource(Map.of("scraper.password", "s3cret"));

        ScraperProperties bound =
                new Binder(source).bind("scraper", ScraperProperties.class).get();

        assertThat(bound).isEqualTo(new ScraperProperties("scraper", "s3cret"));
    }

    @Test
    void theUsernameCanBeSet() {
        var source = new MapConfigurationPropertySource(
                Map.of("scraper.username", "prometheus", "scraper.password", "s3cret"));

        ScraperProperties bound =
                new Binder(source).bind("scraper", ScraperProperties.class).get();

        assertThat(bound).isEqualTo(new ScraperProperties("prometheus", "s3cret"));
    }

    /**
     * What the service binds at startup: the shipped {@code application.properties} plus the
     * environment variables of the process.
     */
    private static Binder bindingTheShippedFileWith(Map<String, Object> environmentVariables) throws IOException {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment
                .getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environmentVariables));
        environment
                .getPropertySources()
                .addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
        return Binder.get(environment);
    }

    @Test
    void startupFailsWhenNoPasswordIsInTheEnvironment() throws IOException {
        Binder binder = bindingTheShippedFileWith(Map.of());

        assertThatThrownBy(() -> binder.bindOrCreate("scraper", ScraperProperties.class))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("scraper.password must be set: the metrics need a credential");
    }

    @Test
    void startupFailsWhenThePasswordInTheEnvironmentIsEmpty() throws IOException {
        Binder binder = bindingTheShippedFileWith(Map.of("SCRAPER_PASSWORD", ""));

        assertThatThrownBy(() -> binder.bindOrCreate("scraper", ScraperProperties.class))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("scraper.password must be set: the metrics need a credential");
    }

    @Test
    void thePasswordAndTheUsernameComeFromTheEnvironment() throws IOException {
        Binder binder = bindingTheShippedFileWith(Map.of("SCRAPER_PASSWORD", "s3cret", "SCRAPER_USERNAME", "prom"));

        assertThat(binder.bindOrCreate("scraper", ScraperProperties.class))
                .isEqualTo(new ScraperProperties("prom", "s3cret"));
    }

    @Test
    void theUsernameDefaultsToScraperWhenOnlyThePasswordIsInTheEnvironment() throws IOException {
        Binder binder = bindingTheShippedFileWith(Map.of("SCRAPER_PASSWORD", "s3cret"));

        assertThat(binder.bindOrCreate("scraper", ScraperProperties.class))
                .isEqualTo(new ScraperProperties("scraper", "s3cret"));
    }
}
