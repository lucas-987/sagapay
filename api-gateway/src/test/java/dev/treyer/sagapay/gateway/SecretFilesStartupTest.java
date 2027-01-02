package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.config.ScraperProperties;
import dev.treyer.sagapay.gateway.support.OwnEventLoops;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Starts the service on the shipped {@code application.properties} alone, with its secrets given as
 * the files of a folder, as a container mounts them.
 */
class SecretFilesStartupTest {

    private static final Map<String, String> SECRETS = Map.of("scraper.password", "scraper-file-password");

    @TempDir
    private Path secrets;

    @ParameterizedTest(name = "{0}")
    @CsvSource({"files with no line break, false", "files that end with a line break, true"})
    void theServiceStartsWithTheSecretsOfItsFiles(String ignoredName, boolean endsWithLineBreak) throws IOException {
        for (Map.Entry<String, String> secret : SECRETS.entrySet()) {
            write(secret.getKey(), secret.getValue() + (endsWithLineBreak ? "\n" : ""));
        }

        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(ScraperProperties.class).password()).isEqualTo("scraper-file-password");
        }
    }

    static Stream<String> secretNames() {
        return SECRETS.keySet().stream().sorted();
    }

    @ParameterizedTest(name = "without the file {0}")
    @MethodSource("secretNames")
    void theServiceDoesNotStartWithoutASecretFile(String missing) throws IOException {
        writeEverySecretExcept(missing);

        assertThatThrownBy(this::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("missing or empty secrets: " + missing);
    }

    @ParameterizedTest(name = "with the file {0} empty")
    @MethodSource("secretNames")
    void theServiceDoesNotStartWithAnEmptySecretFile(String empty) throws IOException {
        writeEverySecretExcept(empty);
        write(empty, "");

        assertThatThrownBy(this::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("missing or empty secrets: " + empty);
    }

    private void writeEverySecretExcept(String excluded) throws IOException {
        for (Map.Entry<String, String> secret : SECRETS.entrySet()) {
            if (!secret.getKey().equals(excluded)) {
                write(secret.getKey(), secret.getValue());
            }
        }
    }

    private void write(String name, String content) throws IOException {
        Files.writeString(secrets.resolve(name), content);
    }

    private ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(ApiGatewayApplication.class, OwnEventLoops.class)
                .web(WebApplicationType.REACTIVE)
                .environment(environmentWithoutTheProcessEnvironment())
                .listeners(withoutTheEnvFile())
                .run(
                        "--spring.config.location=optional:classpath:/application.properties",
                        "--SECRETS_DIR=" + secrets,
                        "--server.port=0",
                        "--management.server.port=0");
    }

    /** The variables may be set on the machine running the test. */
    private static StandardEnvironment environmentWithoutTheProcessEnvironment() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        return environment;
    }

    /** The shipped file imports a local .env, which a developer's machine may hold. */
    private static ApplicationListener<ApplicationEnvironmentPreparedEvent> withoutTheEnvFile() {
        return event -> {
            MutablePropertySources sources = event.getEnvironment().getPropertySources();
            sources.stream()
                    .map(PropertySource::getName)
                    .filter(name -> name.contains("/.env"))
                    .toList()
                    .forEach(sources::remove);
        };
    }
}
