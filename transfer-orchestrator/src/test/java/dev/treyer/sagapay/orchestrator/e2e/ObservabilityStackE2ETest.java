package dev.treyer.sagapay.orchestrator.e2e;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.ComposeContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The stack started with {@code --profile observability}: what Prometheus, the Kafka exporter and
 * Grafana collect and show. The build takes minutes and the compose file publishes fixed host ports
 * (8081 to 8083, 8180, 5432 to 5434, 6379, 29092): they must be free, and the class must not run
 * in parallel with another stack or build.
 */
class ObservabilityStackE2ETest {

    private static final String SCRAPER_PASSWORD = "compose-scraper-password";
    private static final String GRAFANA_ADMIN_PASSWORD = "compose-grafana-password";
    private static final int PROMETHEUS_PORT = 9090;
    private static final int GRAFANA_PORT = 3000;
    private static final Duration STARTUP = Duration.ofMinutes(10);
    private static final Duration COLLECTION = Duration.ofMinutes(2);
    private static final int GATEWAY_PORT = 8080;
    private static final int KEYCLOAK_PORT = 8180;

    private static ComposeContainer stack;
    private static RestClient prometheus;
    private static RestClient grafana;
    private static RestClient gateway;
    private static RestClient keycloak;

    @BeforeAll
    static void startStack() {
        File compose = Paths.get(System.getProperty("user.dir"))
                .getParent()
                .resolve("infra/docker-compose.yml")
                .toFile();
        stack = new ComposeContainer(compose)
                .withBuild(true)
                .withOptions("--profile=observability")
                .withEnv(Map.ofEntries(
                        Map.entry("MAVEN_MIRROR_URL", System.getenv().getOrDefault("MAVEN_MIRROR_URL", "")),
                        Map.entry("SAGAPAY_DB_PASSWORD", "compose-db-password"),
                        Map.entry("LEDGER_APP_PASSWORD", "compose-ledger-password"),
                        Map.entry("ORCHESTRATOR_APP_PASSWORD", "compose-orchestrator-password"),
                        Map.entry("FRAUD_APP_PASSWORD", "compose-fraud-password"),
                        Map.entry("KEYCLOAK_ADMIN_PASSWORD", "compose-keycloak-password"),
                        Map.entry("KEYCLOAK_ENV_FILE", sampleUserPasswords().toString()),
                        Map.entry("ORCHESTRATOR_CLIENT_ID", "transfer-orchestrator"),
                        Map.entry("ORCHESTRATOR_CLIENT_SECRET", "compose-client-secret"),
                        Map.entry("SCRAPER_PASSWORD", SCRAPER_PASSWORD),
                        Map.entry("GRAFANA_ADMIN_PASSWORD", GRAFANA_ADMIN_PASSWORD),
                        Map.entry("SAGAPAY_FRAUD_VERIFICATION_CODE", "compose-verification-code"),
                        Map.entry("GATEWAY_HOST_PORT", String.valueOf(freePort())),
                        Map.entry("PROMETHEUS_HOST_PORT", String.valueOf(freePort())),
                        Map.entry("GRAFANA_HOST_PORT", String.valueOf(freePort()))))
                .withExposedService(
                        "prometheus", PROMETHEUS_PORT, Wait.forHealthcheck().withStartupTimeout(STARTUP))
                .withExposedService(
                        "grafana", GRAFANA_PORT, Wait.forHealthcheck().withStartupTimeout(STARTUP))
                .withExposedService(
                        "api-gateway", GATEWAY_PORT, Wait.forHealthcheck().withStartupTimeout(STARTUP))
                .withExposedService(
                        "keycloak",
                        KEYCLOAK_PORT,
                        Wait.forHttp("/realms/sagapay").withStartupTimeout(STARTUP));
        stack.start();
        prometheus = RestClient.create(baseUrlOf("prometheus", PROMETHEUS_PORT));
        gateway = RestClient.create(baseUrlOf("api-gateway", GATEWAY_PORT));
        keycloak = RestClient.create(baseUrlOf("keycloak", KEYCLOAK_PORT));
        grafana = RestClient.builder()
                .baseUrl(baseUrlOf("grafana", GRAFANA_PORT))
                .defaultHeaders(headers -> headers.setBasicAuth("admin", GRAFANA_ADMIN_PASSWORD))
                .build();
    }

    private static Path sampleUserPasswords() {
        try {
            Path file = Files.createTempFile("keycloak", ".env");
            file.toFile().deleteOnExit();
            return Files.writeString(
                    file,
                    "MARCO_PASSWORD=marco\nINES_PASSWORD=ines\nHUGO_PASSWORD=hugo\nJULIEN_PASSWORD=julien\nGINA_PASSWORD=gina\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stopStack() {
        if (stack != null) {
            stack.stop();
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String baseUrlOf(String service, int port) {
        return "http://" + stack.getServiceHost(service, port) + ":" + stack.getServicePort(service, port);
    }

    private static String senderToken() {
        Map<?, ?> token = keycloak.post()
                .uri("/realms/sagapay/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body("grant_type=password&client_id=sagapay-cli&username=ines&password=ines")
                .retrieve()
                .body(Map.class);
        return (String) token.get("access_token");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> queryPrometheus(String expression) {
        Map<String, Object> answer = prometheus
                .get()
                .uri("/api/v1/query?query={expression}", expression)
                .retrieve()
                .body(Map.class);
        return (List<Map<String, Object>>) ((Map<String, Object>) answer.get("data")).get("result");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> metricOf(Map<String, Object> sample) {
        return (Map<String, String>) sample.get("metric");
    }

    @SuppressWarnings("unchecked")
    private static String valueOf(Map<String, Object> sample) {
        return ((List<String>) sample.get("value")).get(1);
    }

    @Test
    @DisplayName("Prometheus shows every service target up, scraped with the scraper credential")
    void prometheusShowsEveryServiceTargetUp() {
        await().atMost(COLLECTION).untilAsserted(() -> {
            Map<String, String> states = new TreeMap<>();
            queryPrometheus("up").forEach(sample -> states.put(metricOf(sample).get("job"), valueOf(sample)));
            assertThat(states)
                    .isEqualTo(Map.of(
                            "api-gateway", "1",
                            "fraud-detection-service", "1",
                            "kafka-exporter", "1",
                            "ledger-accounts-service", "1",
                            "transfer-orchestrator", "1"));
        });
    }

    @Test
    @DisplayName("The ledger balance gauge is collected")
    void theLedgerBalanceGaugeIsCollected() {
        await().atMost(COLLECTION).untilAsserted(() -> {
            List<Map<String, Object>> samples = queryPrometheus("balance_accounts");
            assertThat(samples)
                    .extracting(sample -> metricOf(sample).get("application"))
                    .containsExactly("ledger-accounts-service");
        });
    }

    @Test
    @DisplayName("The Kafka consumer lag of the fraud consumer is visible")
    void theKafkaConsumerLagOfTheFraudConsumerIsVisible() {
        // The exporter lists a group's lag once the group has committed an offset: one transfer
        // makes the fraud consumer read the topic.
        String token = senderToken();
        UUID recipientId = E2ESupport.lookupAccountId(gateway, "marco", token);
        gateway.post()
                .uri("/v1/transfers")
                .headers(headers -> headers.setBearerAuth(token))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"toUserId\": \"%s\", \"amount\": {\"currency\": \"EUR\", \"amount\": \"1.00\"}}"
                        .formatted(recipientId))
                .retrieve()
                .toBodilessEntity();
        await().atMost(COLLECTION)
                .untilAsserted(
                        () -> assertThat(queryPrometheus("kafka_consumergroup_lag{consumergroup=\"fraud-screening\"}"))
                                .isNotEmpty());
    }

    @Test
    @DisplayName("Prometheus loads the three alert rules")
    @SuppressWarnings("unchecked")
    void prometheusLoadsTheThreeAlertRules() {
        Map<String, Object> answer =
                prometheus.get().uri("/api/v1/rules").retrieve().body(Map.class);
        List<Map<String, Object>> groups =
                (List<Map<String, Object>>) ((Map<String, Object>) answer.get("data")).get("groups");

        assertThat(groups.stream()
                        .flatMap(group -> ((List<Map<String, Object>>) group.get("rules")).stream())
                        .map(rule -> rule.get("name")))
                .containsExactlyInAnyOrder("OutboxNotDraining", "OutboxKeyQuarantined", "ConfirmationWindowShortened");
    }

    @Test
    @DisplayName("Grafana starts with its data source and its views provisioned")
    @SuppressWarnings("unchecked")
    void grafanaStartsWithItsDataSourceAndItsViewsProvisioned() {
        List<Map<String, Object>> sources =
                grafana.get().uri("/api/datasources").retrieve().body(List.class);
        List<Map<String, Object>> dashboards =
                grafana.get().uri("/api/search?type=dash-db").retrieve().body(List.class);

        assertThat(sources)
                .extracting(source -> source.get("uid"), source -> source.get("type"), source -> source.get("url"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("prometheus", "prometheus", "http://prometheus:9090"));
        assertThat(dashboards.stream().map(dashboard -> dashboard.get("title")))
                .containsExactlyInAnyOrder("Services", "Saga", "Outbox", "Kafka lag", "Ledger balance");
    }

    @Test
    @DisplayName("Grafana reaches Prometheus through its provisioned data source")
    @SuppressWarnings("unchecked")
    void grafanaReachesPrometheusThroughItsProvisionedDataSource() {
        Map<String, Object> health = grafana.get()
                .uri("/api/datasources/uid/prometheus/health")
                .retrieve()
                .body(Map.class);

        assertThat(health.get("status")).isEqualTo("OK");
    }
}
