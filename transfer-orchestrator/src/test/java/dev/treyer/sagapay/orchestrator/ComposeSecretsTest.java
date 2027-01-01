package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** How the secrets of the compose file reach its containers: as files, never in an environment. */
class ComposeSecretsTest {

    private static final Path COMPOSE_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/docker-compose.yml");

    // Every variable of .env that holds a secret, each given a value no other text holds.
    private static final List<String> SECRET_VARIABLES = List.of(
            "LEDGER_DB_PASSWORD",
            "ORCHESTRATOR_DB_PASSWORD",
            "FRAUD_DB_PASSWORD",
            "LEDGER_APP_PASSWORD",
            "ORCHESTRATOR_APP_PASSWORD",
            "FRAUD_APP_PASSWORD",
            "SAGAPAY_FRAUD_VERIFICATION_CODE",
            "SCRAPER_PASSWORD",
            "GRAFANA_ADMIN_PASSWORD",
            "KEYCLOAK_ADMIN_PASSWORD",
            "APICURIO_DB_PASSWORD",
            "FRAUD_CONNECTOR_PASSWORD",
            "ORCHESTRATOR_CONNECTOR_PASSWORD",
            "ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD",
            "FRAUD_OUTBOX_MONITOR_PASSWORD");

    private static final String MARKER = "marker-of-";

    @TempDir
    private Path directory;

    @Test
    void noSecretIsInTheEnvironmentOfAContainer() throws Exception {
        Map<String, List<String>> exposed = new TreeMap<>();
        resolvedServices().properties().forEach(service -> {
            JsonNode environment = service.getValue().path("environment");
            environment.properties().forEach(variable -> {
                if (variable.getValue().asString("").contains(MARKER)) {
                    exposed.computeIfAbsent(service.getKey(), name -> new ArrayList<>())
                            .add(variable.getKey());
                }
            });
        });

        assertThat(exposed).isEmpty();
    }

    /** The services as Compose resolves them, the observability ones included. */
    private JsonNode resolvedServices() throws IOException, InterruptedException {
        // A marked password, so that a file read into an environment would show.
        Path userPasswords =
                Files.writeString(directory.resolve("keycloak.env"), "MARCO_PASSWORD=" + MARKER + "MARCO_PASSWORD\n");
        ProcessBuilder builder = new ProcessBuilder(
                "docker",
                "compose",
                "-f",
                COMPOSE_FILE.toString(),
                "--profile",
                "observability",
                "config",
                "--format",
                "json");
        SECRET_VARIABLES.forEach(name -> builder.environment().put(name, MARKER + name));
        builder.environment().put("KEYCLOAK_ENV_FILE", userPasswords.toString());
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        Process process = builder.start();
        byte[] configuration = process.getInputStream().readAllBytes();
        assertThat(process.waitFor()).isZero();
        return JsonMapper.builder().build().readTree(configuration).get("services");
    }

    static Stream<Arguments> mountedSecrets() {
        Map<String, String> scraper = Map.of("source", "scraper_password", "target", "scraper.password");
        return Stream.of(
                Arguments.of("postgres-ledger", List.of("ledger_db_password")),
                Arguments.of("postgres-orchestrator", List.of("orchestrator_db_password")),
                Arguments.of("postgres-fraud", List.of("fraud_db_password")),
                Arguments.of(
                        "ledger-accounts-service",
                        List.of(
                                Map.of("source", "ledger_db_password", "target", "LEDGER_DB_PASSWORD"),
                                Map.of("source", "ledger_app_password", "target", "LEDGER_APP_PASSWORD"),
                                scraper)),
                Arguments.of(
                        "transfer-orchestrator",
                        List.of(
                                Map.of("source", "orchestrator_db_password", "target", "ORCHESTRATOR_DB_PASSWORD"),
                                Map.of("source", "orchestrator_app_password", "target", "ORCHESTRATOR_APP_PASSWORD"),
                                Map.of(
                                        "source",
                                        "fraud_verification_code",
                                        "target",
                                        "SAGAPAY_FRAUD_VERIFICATION_CODE"),
                                scraper)),
                Arguments.of(
                        "fraud-detection-service",
                        List.of(
                                Map.of("source", "fraud_db_password", "target", "FRAUD_DB_PASSWORD"),
                                Map.of("source", "fraud_app_password", "target", "FRAUD_APP_PASSWORD"),
                                scraper)),
                Arguments.of("api-gateway", List.of(scraper)),
                Arguments.of(
                        "keycloak",
                        List.of(
                                "keycloak_admin_password",
                                Map.of("source", "keycloak_user_passwords", "target", "keycloak.env"))),
                Arguments.of("prometheus", List.of("scraper_password")),
                Arguments.of("grafana", List.of("grafana_admin_password")),
                Arguments.of("postgres-apicurio", List.of("apicurio_db_password")),
                Arguments.of("apicurio", List.of("apicurio_db_password")),
                Arguments.of("kafka-connect", List.of("fraud_connector_password", "orchestrator_connector_password")),
                Arguments.of("fraud-outbox-init", List.of("fraud_db_password", "fraud_connector_password")),
                Arguments.of(
                        "orchestrator-outbox-init",
                        List.of("orchestrator_db_password", "orchestrator_connector_password")),
                Arguments.of(
                        "outbox-monitor-init",
                        List.of(
                                "orchestrator_db_password",
                                "fraud_db_password",
                                "orchestrator_outbox_monitor_password",
                                "fraud_outbox_monitor_password")),
                Arguments.of("postgres-orchestrator-exporter", List.of("orchestrator_outbox_monitor_password")),
                Arguments.of("postgres-fraud-exporter", List.of("fraud_outbox_monitor_password")));
    }

    @ParameterizedTest(name = "{0} mounts its own secrets and no other")
    @MethodSource("mountedSecrets")
    @SuppressWarnings("unchecked")
    void eachContainerMountsItsOwnSecretsOnly(String service, List<Object> secrets) throws IOException {
        Map<String, Map<String, Object>> services =
                (Map<String, Map<String, Object>>) compose().get("services");

        assertThat(services.get(service).get("secrets")).isEqualTo(secrets);
    }

    @Test
    void everySecretIsMadeFromItsVariableOrFile() throws IOException {
        assertThat(compose().get("secrets"))
                .isEqualTo(Map.ofEntries(
                        secretOfVariable("keycloak_admin_password", "KEYCLOAK_ADMIN_PASSWORD"),
                        Map.entry("keycloak_user_passwords", Map.of("file", "${KEYCLOAK_ENV_FILE:-./keycloak.env}")),
                        secretOfVariable("ledger_db_password", "LEDGER_DB_PASSWORD"),
                        secretOfVariable("orchestrator_db_password", "ORCHESTRATOR_DB_PASSWORD"),
                        secretOfVariable("fraud_db_password", "FRAUD_DB_PASSWORD"),
                        secretOfVariable("ledger_app_password", "LEDGER_APP_PASSWORD"),
                        secretOfVariable("orchestrator_app_password", "ORCHESTRATOR_APP_PASSWORD"),
                        secretOfVariable("fraud_app_password", "FRAUD_APP_PASSWORD"),
                        secretOfVariable("fraud_verification_code", "SAGAPAY_FRAUD_VERIFICATION_CODE"),
                        secretOfVariable("scraper_password", "SCRAPER_PASSWORD"),
                        secretOfVariable("grafana_admin_password", "GRAFANA_ADMIN_PASSWORD"),
                        secretOfVariable("apicurio_db_password", "APICURIO_DB_PASSWORD"),
                        secretOfVariable("fraud_connector_password", "FRAUD_CONNECTOR_PASSWORD"),
                        secretOfVariable("orchestrator_connector_password", "ORCHESTRATOR_CONNECTOR_PASSWORD"),
                        secretOfVariable(
                                "orchestrator_outbox_monitor_password", "ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD"),
                        secretOfVariable("fraud_outbox_monitor_password", "FRAUD_OUTBOX_MONITOR_PASSWORD")));
    }

    private static Map.Entry<String, Map<String, String>> secretOfVariable(String secret, String variable) {
        return Map.entry(secret, Map.of("environment", variable));
    }

    private static Map<String, Object> compose() throws IOException {
        try (Reader reader = Files.newBufferedReader(COMPOSE_FILE)) {
            return new Yaml().load(reader);
        }
    }
}
