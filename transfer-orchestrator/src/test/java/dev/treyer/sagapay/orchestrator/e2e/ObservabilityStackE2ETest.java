package dev.treyer.sagapay.orchestrator.e2e;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.ComposeContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The stack started with {@code --profile observability}: what Prometheus, the Kafka exporter,
 * the Collector, Tempo, Loki and Grafana collect and show. The build takes minutes and the compose
 * file publishes fixed host ports (8081 to 8083, 8180, 5432 to 5434, 6379, 29092): they must be
 * free, and the class must not run in parallel with another stack or build.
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

    @TempDir
    private static Path certificates;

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
        E2ESupport.generateCertificates(certificates);
        stack = new ComposeContainer(compose)
                .withBuild(true)
                .withOptions("--profile=observability")
                .withEnv(Map.ofEntries(
                        Map.entry("MAVEN_MIRROR_URL", System.getenv().getOrDefault("MAVEN_MIRROR_URL", "")),
                        Map.entry("LEDGER_DB_PASSWORD", "compose-db-password"),
                        Map.entry("ORCHESTRATOR_DB_PASSWORD", "compose-db-password"),
                        Map.entry("FRAUD_DB_PASSWORD", "compose-db-password"),
                        Map.entry("APICURIO_DB_PASSWORD", "compose-db-password"),
                        Map.entry("LEDGER_APP_PASSWORD", "compose-ledger-password"),
                        Map.entry("ORCHESTRATOR_APP_PASSWORD", "compose-orchestrator-password"),
                        Map.entry("FRAUD_APP_PASSWORD", "compose-fraud-password"),
                        Map.entry("FRAUD_CONNECTOR_PASSWORD", "compose-connector-password"),
                        Map.entry("ORCHESTRATOR_CONNECTOR_PASSWORD", "compose-connector-password"),
                        Map.entry("KEYCLOAK_ADMIN_PASSWORD", "compose-keycloak-password"),
                        Map.entry("KEYCLOAK_ENV_FILE", sampleUserPasswords().toString()),
                        Map.entry("SAGAPAY_CERTS_DIR", certificates.toString()),
                        Map.entry("ORCHESTRATOR_CLIENT_ID", "transfer-orchestrator"),
                        Map.entry("SCRAPER_PASSWORD", SCRAPER_PASSWORD),
                        Map.entry("GRAFANA_ADMIN_PASSWORD", GRAFANA_ADMIN_PASSWORD),
                        Map.entry("ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD", "compose-monitor-password"),
                        Map.entry("FRAUD_OUTBOX_MONITOR_PASSWORD", "compose-monitor-password"),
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
            // Keycloak's container mounts the file with these permissions and runs as a user of its own.
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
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
                            "postgres-fraud", "1",
                            "fraud-detection-service", "1",
                            "kafka-connect", "1",
                            "kafka-exporter", "1",
                            "ledger-accounts-service", "1",
                            "postgres-orchestrator", "1",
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
    @DisplayName("Prometheus loads the seven alert rules")
    @SuppressWarnings("unchecked")
    void prometheusLoadsTheSevenAlertRules() {
        Map<String, Object> answer =
                prometheus.get().uri("/api/v1/rules").retrieve().body(Map.class);
        List<Map<String, Object>> groups =
                (List<Map<String, Object>>) ((Map<String, Object>) answer.get("data")).get("groups");

        assertThat(groups.stream()
                        .flatMap(group -> ((List<Map<String, Object>>) group.get("rules")).stream())
                        .map(rule -> rule.get("name")))
                .containsExactlyInAnyOrder(
                        "ConfirmationWindowShortened",
                        "GatewayCircuitBreakerOpen",
                        "OutboxConnectorNotRunning",
                        "ReplicationSlotLogRetained",
                        "ReplicationSlotNotReported",
                        "GatewayUserLimitUnavailable",
                        "CertificateExpiringSoon");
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
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("prometheus", "prometheus", "http://prometheus:9090"),
                        org.assertj.core.groups.Tuple.tuple("tempo", "tempo", "http://tempo:3200"),
                        org.assertj.core.groups.Tuple.tuple("loki", "loki", "http://loki:3100"));
        assertThat(dashboards.stream().map(dashboard -> dashboard.get("title")))
                .containsExactlyInAnyOrder("Services", "Saga", "Kafka lag", "Ledger balance", "Outbox");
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

    private static final Duration SHIPPING = Duration.ofMinutes(3);

    /** Sends a transfer under a trace id the test chose, so that the trace and the logs can be found by it. */
    private static UUID sendTransferInTrace(String traceId) {
        String token = senderToken();
        UUID recipientId = E2ESupport.lookupAccountId(gateway, "marco", token);
        Map<?, ?> created = gateway.post()
                .uri("/v1/transfers")
                .headers(headers -> headers.setBearerAuth(token))
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"toUserId\": \"%s\", \"amount\": {\"currency\": \"EUR\", \"amount\": \"1.00\"}}"
                        .formatted(recipientId))
                .retrieve()
                .body(Map.class);
        return UUID.fromString((String) created.get("id"));
    }

    private static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** The services whose spans Tempo holds for the trace, read through Grafana's data source. */
    @SuppressWarnings("unchecked")
    private static Set<String> servicesOfTrace(String traceId) {
        Map<String, Object> trace = grafana.get()
                .uri("/api/datasources/proxy/uid/tempo/api/traces/{traceId}", traceId)
                .retrieve()
                .body(Map.class);
        Set<String> services = new TreeSet<>();
        for (Map<String, Object> batch : (List<Map<String, Object>>) trace.get("batches")) {
            Map<String, Object> resource = (Map<String, Object>) batch.get("resource");
            for (Map<String, Object> attribute : (List<Map<String, Object>>) resource.get("attributes")) {
                if (attribute.get("key").equals("service.name")) {
                    services.add((String) ((Map<String, Object>) attribute.get("value")).get("stringValue"));
                }
            }
        }
        return services;
    }

    /** The number of traces Tempo holds with a span of the service, found by a TraceQL search. */
    @SuppressWarnings("unchecked")
    private static int tracesWithSpansOf(String service) {
        long nowSeconds = System.currentTimeMillis() / 1000;
        Map<String, Object> answer = grafana.get()
                .uri(
                        "/api/datasources/proxy/uid/tempo/api/search?q={query}&start={start}&end={end}&limit=20",
                        "{ resource.service.name = \"" + service + "\" }",
                        nowSeconds - 3600,
                        nowSeconds + 3600)
                .retrieve()
                .body(Map.class);
        return ((List<Object>) answer.get("traces")).size();
    }

    @Test
    @DisplayName(
            "A transfer sent through the gateway and cleared by the screening shows the four services in one trace")
    void aTransferShowsTheFourServicesInOneTrace() {
        String traceId = newTraceId();

        sendTransferInTrace(traceId);

        await().atMost(SHIPPING)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(servicesOfTrace(traceId))
                        .containsExactly(
                                "api-gateway",
                                "fraud-detection-service",
                                "ledger-accounts-service",
                                "transfer-orchestrator"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"api-gateway", "ledger-accounts-service", "transfer-orchestrator", "fraud-detection-service"})
    @DisplayName("The spans of every service reach Tempo")
    void theSpansOfEveryServiceReachTempo(String service) {
        sendTransferInTrace(newTraceId());

        await().atMost(SHIPPING)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(tracesWithSpansOf(service)).isPositive());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "api-gateway, ApiGatewayApplication",
        "ledger-accounts-service, LedgerAccountsServiceApplication",
        "transfer-orchestrator, TransferOrchestratorApplication",
        "fraud-detection-service, FraudDetectionServiceApplication"
    })
    @DisplayName("The startup line of every service is found in Loki by its service, with no trace id")
    void theStartupLineOfEveryServiceIsFoundInLoki(String service, String application) {
        await().atMost(SHIPPING)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(messagesWithoutTraceIdOf(service))
                        .filteredOn(message -> message.startsWith("Started " + application + " in "))
                        .hasSize(1));
    }

    /** The log lines of the trace as Loki returns them: service, transfer id field and message. */
    @SuppressWarnings("unchecked")
    private static List<List<String>> logLinesOfTrace(String traceId) {
        long now = System.currentTimeMillis();
        Map<String, Object> answer = grafana.get()
                .uri(
                        "/api/datasources/proxy/uid/loki/loki/api/v1/query_range?query={query}&start={start}&end={end}&limit=1000&direction=forward",
                        "{service_name=~\".+\"} | trace_id=\"" + traceId + "\"",
                        (now - 3_600_000L) * 1_000_000L,
                        (now + 3_600_000L) * 1_000_000L)
                .retrieve()
                .body(Map.class);
        List<List<String>> lines = new ArrayList<>();
        for (Map<String, Object> stream :
                (List<Map<String, Object>>) ((Map<String, Object>) answer.get("data")).get("result")) {
            Map<String, String> labels = (Map<String, String>) stream.get("stream");
            for (List<String> value : (List<List<String>>) stream.get("values")) {
                lines.add(List.of(labels.get("service_name"), labels.getOrDefault("transfer_id", ""), value.get(1)));
            }
        }
        lines.sort(Comparator.comparing((List<String> line) -> line.get(0)).thenComparing(line -> line.get(2)));
        return lines;
    }

    /** The number of log lines the Collector has read since it started, read from inside the network. */
    private static long logLinesReadByTheCollector() throws Exception {
        org.testcontainers.containers.Container.ExecResult metrics = stack.getContainerByServiceName("grafana")
                .orElseThrow()
                .execInContainer("wget", "-q", "-O", "-", "http://otel-collector:8888/metrics");
        assertThat(metrics.getExitCode()).isZero();
        return metrics.getStdout()
                .lines()
                .filter(line -> line.startsWith("otelcol_receiver_accepted_log_records"))
                .mapToLong(line -> (long) Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .sum();
    }

    @Test
    @DisplayName(
            "The log lines of the orchestrator, the ledger and fraud for a transfer are found in Loki by its trace id, with its transfer id as a field")
    void theLogLinesOfATransferAreFoundByItsTraceIdWithItsTransferIdAsAField() {
        String traceId = newTraceId();

        UUID transferId = sendTransferInTrace(traceId);

        await().atMost(SHIPPING)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(logLinesOfTrace(traceId))
                        .containsExactly(
                                List.of("fraud-detection-service", transferId.toString(), "fraud decision stored"),
                                List.of("ledger-accounts-service", transferId.toString(), "funds reserved"),
                                List.of("ledger-accounts-service", transferId.toString(), "transfer posted"),
                                List.of(
                                        "transfer-orchestrator",
                                        transferId.toString(),
                                        "funds reserved, transfer in screening"),
                                List.of(
                                        "transfer-orchestrator",
                                        transferId.toString(),
                                        "transfer cleared by fraud screening"),
                                List.of("transfer-orchestrator", transferId.toString(), "transfer initiated"),
                                List.of("transfer-orchestrator", transferId.toString(), "transfer posted")));
    }

    /** The lines the four services have written to their log files so far. */
    private static long logLinesInTheFiles() throws Exception {
        long lines = 0;
        for (String service :
                List.of("api-gateway", "ledger-accounts-service", "transfer-orchestrator", "fraud-detection-service")) {
            lines += Long.parseLong(stack.getContainerByServiceName(service)
                    .orElseThrow()
                    .execInContainer("sh", "-c", "cat /var/log/sagapay/*.log | wc -l")
                    .getStdout()
                    .trim());
        }
        return lines;
    }

    /**
     * Whether the Collector has read exactly the lines written since the given count. The files are
     * counted before and after the Collector's counter: a line written in between makes the answer
     * false, never a wrong equality.
     */
    private static boolean theCollectorHasReadTheFilesSince(long linesAlreadyShipped) throws Exception {
        long filesBefore = logLinesInTheFiles();
        long read = logLinesReadByTheCollector();
        long filesAfter = logLinesInTheFiles();
        return filesBefore == filesAfter && read == filesAfter - linesAlreadyShipped;
    }

    /** What the Collector has written to its own log so far. */
    private static String logOfTheCollector() throws Exception {
        StringBuilder log = new StringBuilder();
        DockerClientFactory.instance()
                .client()
                .logContainerCmd(stack.getContainerByServiceName("otel-collector")
                        .orElseThrow()
                        .getContainerId())
                .withStdOut(true)
                .withStdErr(true)
                .exec(
                        new com.github.dockerjava.api.async.ResultCallback.Adapter<
                                com.github.dockerjava.api.model.Frame>() {
                            @Override
                            public void onNext(com.github.dockerjava.api.model.Frame frame) {
                                log.append(new String(frame.getPayload(), java.nio.charset.StandardCharsets.UTF_8));
                            }
                        })
                .awaitCompletion();
        return log.toString();
    }

    /** The messages of the lines of a service that carry no trace id, as Loki returns them. */
    @SuppressWarnings("unchecked")
    private static List<String> messagesWithoutTraceIdOf(String service) {
        long now = System.currentTimeMillis();
        Map<String, Object> answer = grafana.get()
                .uri(
                        "/api/datasources/proxy/uid/loki/loki/api/v1/query_range?query={query}&start={start}&end={end}&limit=1000&direction=forward",
                        "{service_name=\"" + service + "\"} | trace_id=\"\" |= \"Started \"",
                        (now - 3_600_000L) * 1_000_000L,
                        (now + 3_600_000L) * 1_000_000L)
                .retrieve()
                .body(Map.class);
        List<String> messages = new ArrayList<>();
        for (Map<String, Object> stream :
                (List<Map<String, Object>>) ((Map<String, Object>) answer.get("data")).get("result")) {
            for (List<String> value : (List<List<String>>) stream.get("values")) {
                messages.add(value.get(1));
            }
        }
        return messages;
    }

    @Test
    @DisplayName("A log line without trace id nor span id reaches Loki and the Collector reports no operator error")
    void aLogLineWithoutTraceIdNorSpanIdReachesLokiAndTheCollectorReportsNoOperatorError() throws Exception {
        // The startup line of the orchestrator is written outside any request: it has neither id.
        await().atMost(SHIPPING)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(messagesWithoutTraceIdOf("transfer-orchestrator"))
                        .singleElement()
                        .asString()
                        .startsWith("Started TransferOrchestratorApplication in "));

        assertThat(logOfTheCollector()).doesNotContain("Failed to process entry");
    }

    @Test
    @DisplayName("Restarting the Collector does not resend the logs already shipped")
    void restartingTheCollectorDoesNotResendTheLogsAlreadyShipped() throws Exception {
        sendTransferInTrace(newTraceId());
        // The Collector has read every line written so far, and nothing is being written.
        await().atMost(SHIPPING)
                .during(Duration.ofSeconds(10))
                .ignoreExceptions()
                .until(() -> theCollectorHasReadTheFilesSince(0) && logLinesInTheFiles() > 0);
        long linesBeforeRestart = logLinesInTheFiles();

        DockerClientFactory.instance()
                .client()
                .restartContainerCmd(stack.getContainerByServiceName("otel-collector")
                        .orElseThrow()
                        .getContainerId())
                .exec();

        // The counter restarts at zero: a Collector that kept its offsets reads only the lines
        // written since, whereas one that lost them would read every line of every file again.
        await().atMost(SHIPPING)
                .during(Duration.ofSeconds(10))
                .ignoreExceptions()
                .until(() -> theCollectorHasReadTheFilesSince(linesBeforeRestart));
    }
}
