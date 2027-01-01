package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.orchestrator.config.ScraperProperties;
import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Starts the service on the shipped {@code application.properties} alone, with its secrets given as
 * the files of a folder, as a container mounts them.
 */
class SecretFilesStartupTest {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
            .withDatabaseName("orchestrator_svc")
            .withUsername("sagapay")
            .withPassword("owner-file-password");

    private static final Map<String, String> SECRETS = Map.of(
            "ORCHESTRATOR_DB_PASSWORD", "owner-file-password",
            "ORCHESTRATOR_APP_PASSWORD", "orchestrator-file-password",
            "SAGAPAY_FRAUD_VERIFICATION_CODE", "code-file-value",
            "scraper.password", "scraper-file-password");

    @TempDir
    private Path secrets;

    @BeforeAll
    static void startDatabase() {
        POSTGRES.start();
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @TempDir
    private static Path certificates;

    @BeforeAll
    static void issueCertificates() {
        TestCertificates.generate(certificates);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"files with no line break, false", "files that end with a line break, true"})
    void theServiceStartsWithTheSecretsOfItsFiles(String ignoredName, boolean endsWithLineBreak) throws IOException {
        for (Map.Entry<String, String> secret : SECRETS.entrySet()) {
            write(secret.getKey(), secret.getValue() + (endsWithLineBreak ? "\n" : ""));
        }

        try (ConfigurableApplicationContext context = start()) {
            // The migration account and the application account both logged in with the file's password.
            assertThat(new JdbcTemplate(context.getBean(DataSource.class))
                            .queryForObject("select current_user", String.class))
                    .isEqualTo("orchestrator_app");
            assertThat(context.getBean(ScraperProperties.class).password()).isEqualTo("scraper-file-password");
            assertThat(context.getEnvironment().getProperty("sagapay.fraud.verification-code"))
                    .isEqualTo("code-file-value");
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
        return new SpringApplicationBuilder(TransferOrchestratorApplication.class)
                .web(WebApplicationType.SERVLET)
                .environment(environmentWithoutTheProcessEnvironment())
                .listeners(withoutTheEnvFile())
                .run(
                        "--spring.config.location=optional:classpath:/application.properties",
                        "--SECRETS_DIR=" + secrets,
                        "--server.port=0",
                        "--management.server.port=0",
                        "--spring.flyway.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--schema-registry.url=" + SchemaRegistryContainer.url(),
                        // No broker: never the one a stack of the machine may run.
                        "--spring.kafka.bootstrap-servers=localhost:1",
                        "--ORCHESTRATOR_CLIENT_ID=transfer-orchestrator",
                        "--ORCHESTRATOR_CERTS_DIR=" + certificates.resolve("transfer-orchestrator"));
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
