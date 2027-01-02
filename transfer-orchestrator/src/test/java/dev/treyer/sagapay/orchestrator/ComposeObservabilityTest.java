package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The observability profile of the compose file and the files it mounts: which services it adds,
 * how Prometheus reaches the services and what Grafana provisions. It proves the declared shape;
 * {@code ObservabilityStackE2ETest} proves the stack collects what it says.
 */
class ComposeObservabilityTest {

    private static final Path INFRA =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra");

    private static final Path PROMETHEUS = INFRA.resolve("observability/prometheus");

    private static final Path GRAFANA = INFRA.resolve("observability/grafana");

    private static final Set<String> OBSERVABILITY_SERVICES = Set.of(
            "prometheus",
            "kafka-exporter",
            "outbox-monitor-init",
            "postgres-orchestrator-exporter",
            "postgres-fraud-exporter",
            "grafana",
            "otel-collector",
            "tempo",
            "loki");

    private static final List<String> SERVICES_WITH_LOGS =
            List.of("api-gateway", "ledger-accounts-service", "transfer-orchestrator", "fraud-detection-service");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> yamlOf(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file)) {
            return new Yaml().load(reader);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> servicesOfCompose() throws IOException {
        return (Map<String, Map<String, Object>>)
                yamlOf(INFRA.resolve("docker-compose.yml")).get("services");
    }

    private static Set<String> servicesStartedBy(String... composeArguments) throws IOException, InterruptedException {
        List<String> command = Stream.concat(
                        Stream.of(
                                "docker",
                                "compose",
                                "-f",
                                INFRA.resolve("docker-compose.yml").toString()),
                        Stream.concat(Stream.of(composeArguments), Stream.of("config", "--services")))
                .toList();
        Process process = new ProcessBuilder(command).start();
        String services = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).isZero();
        return new TreeSet<>(List.of(services.split("\\R")));
    }

    @Test
    void aPlainUpStartsNoObservabilityService() throws Exception {
        assertThat(servicesStartedBy()).doesNotContainAnyElementsOf(OBSERVABILITY_SERVICES);
    }

    @Test
    void theObservabilityProfileAddsTheMetricTraceAndLogServices() throws Exception {
        Set<String> added = new TreeSet<>(servicesStartedBy("--profile", "observability"));
        added.removeAll(servicesStartedBy());

        assertThat(added).isEqualTo(new TreeSet<>(OBSERVABILITY_SERVICES));
    }

    @Test
    void onlyTheObservabilityServicesCarryTheProfile() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        assertThat(services.entrySet().stream()
                        .filter(service -> List.of("observability")
                                .equals(service.getValue().get("profiles")))
                        .map(Map.Entry::getKey))
                .containsExactlyInAnyOrderElementsOf(OBSERVABILITY_SERVICES);
        assertThat(services.entrySet().stream()
                        .filter(service -> service.getValue().containsKey("profiles"))
                        .count())
                .isEqualTo(OBSERVABILITY_SERVICES.size());
    }

    @Test
    void thePublishedPortsOfTheObservabilityServicesBindTheLoopbackAddress() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        assertThat(services.get("prometheus").get("ports"))
                .isEqualTo(List.of("127.0.0.1:${PROMETHEUS_HOST_PORT:-9090}:9090"));
        assertThat(services.get("grafana").get("ports"))
                .isEqualTo(List.of("127.0.0.1:${GRAFANA_HOST_PORT:-3000}:3000"));
        assertThat(services.get("kafka-exporter")).doesNotContainKey("ports");
    }

    @Test
    void noLokiTempoOrCollectorPortIsPublishedToTheHost() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        assertThat(services.get("loki")).doesNotContainKey("ports");
        assertThat(services.get("tempo")).doesNotContainKey("ports");
        assertThat(services.get("otel-collector")).doesNotContainKey("ports");
    }

    @Test
    void theServicesExportTheirSpansToTheCollector() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        for (String service : SERVICES_WITH_LOGS) {
            assertThat(environmentOf(services.get(service)))
                    .as(service)
                    .containsEntry("OTLP_TRACING_ENDPOINT", "http://otel-collector:4318/v1/traces");
        }
    }

    @Test
    void theServicesTakeTheBoundsOfTheirLogFilesFromTheEnvironment() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        for (String service : SERVICES_WITH_LOGS) {
            assertThat(environmentOf(services.get(service)))
                    .as(service)
                    .containsEntry("LOG_FILE_MAX_SIZE", "${LOG_FILE_MAX_SIZE:-10MB}")
                    .containsEntry("LOG_FILE_MAX_FILES", "${LOG_FILE_MAX_FILES:-4}");
        }
    }

    @Test
    void everyContainerBoundsItsStandardOutputOnDisk() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        assertThat(services)
                .allSatisfy((name, service) -> assertThat(service.get("logging"))
                        .as(name)
                        .isEqualTo(
                                Map.of("driver", "json-file", "options", Map.of("max-size", "10m", "max-file", "5"))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> environmentOf(Map<String, Object> service) {
        return (Map<String, Object>) service.get("environment");
    }

    @SuppressWarnings("unchecked")
    @Test
    void everyServiceKeepsItsLogFilesInItsOwnNamedVolumeWhateverTheProfile() throws IOException {
        Map<String, Object> compose = yamlOf(INFRA.resolve("docker-compose.yml"));
        Map<String, Map<String, Object>> services = servicesOfCompose();

        for (String service : SERVICES_WITH_LOGS) {
            assertThat((List<Object>) services.get(service).get("volumes"))
                    .as(service)
                    .contains(service + "-logs:/var/log/sagapay");
            assertThat(services.get(service)).as(service).doesNotContainKey("profiles");
        }
        assertThat(((Map<String, Object>) compose.get("volumes")).keySet())
                .contains(
                        "api-gateway-logs",
                        "ledger-accounts-service-logs",
                        "transfer-orchestrator-logs",
                        "fraud-detection-service-logs");
    }

    @ParameterizedTest(name = "the image of {0} writes its logs to a folder its user owns")
    @ValueSource(
            strings = {"api-gateway", "ledger-accounts-service", "transfer-orchestrator", "fraud-detection-service"})
    void theImageOfEachServiceOwnsItsLogFolderForTheNamedVolume(String service) throws IOException {
        List<String> lines = Files.readAllLines(INFRA.getParent().resolve(service + "/Dockerfile"));

        assertThat(lines)
                .contains(
                        "RUN mkdir -p /var/log/sagapay && chown sagapay:sagapay /var/log/sagapay",
                        "ENV LOG_FILE_DIR=/var/log/sagapay");
        assertThat(lines.indexOf("RUN mkdir -p /var/log/sagapay && chown sagapay:sagapay /var/log/sagapay"))
                .isLessThan(lines.indexOf("USER sagapay"));
    }

    @ParameterizedTest(name = "{0} carries the OTLP span exporter")
    @ValueSource(
            strings = {"api-gateway", "ledger-accounts-service", "transfer-orchestrator", "fraud-detection-service"})
    void everyServiceCarriesTheOtlpSpanExporterItsEndpointSettingNeeds(String service) throws IOException {
        // Without the exporter the OTLP endpoint property configures nothing and no span leaves the service.
        assertThat(Files.readString(INFRA.getParent().resolve(service + "/pom.xml")))
                .contains("<artifactId>opentelemetry-exporter-otlp</artifactId>");
    }

    @Test
    void theCollectorReadsTheLogVolumesReadOnlyAndKeepsItsOffsetsInANamedVolume() throws IOException {
        Map<String, Object> collector = servicesOfCompose().get("otel-collector");

        assertThat(collector.get("volumes"))
                .isEqualTo(List.of(
                        "./observability/otel-collector/config.yaml:/etc/otelcol/config.yaml:ro",
                        "api-gateway-logs:/var/log/sagapay/api-gateway:ro",
                        "ledger-accounts-service-logs:/var/log/sagapay/ledger-accounts-service:ro",
                        "transfer-orchestrator-logs:/var/log/sagapay/transfer-orchestrator:ro",
                        "fraud-detection-service-logs:/var/log/sagapay/fraud-detection-service:ro",
                        "otel-collector-offsets:/var/lib/otelcol/storage"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void theCollectorForwardsSpansToTempoAndParsedLogsToLoki() throws IOException {
        Map<String, Object> configuration = yamlOf(INFRA.resolve("observability/otel-collector/config.yaml"));
        Map<String, Object> pipelines =
                (Map<String, Object>) ((Map<String, Object>) configuration.get("service")).get("pipelines");

        assertThat(pipelines)
                .isEqualTo(Map.of(
                        "traces",
                        Map.of(
                                "receivers", List.of("otlp"),
                                "processors", List.of("resource", "batch"),
                                "exporters", List.of("otlphttp/tempo")),
                        "logs",
                        Map.of(
                                "receivers", List.of("filelog"),
                                "processors", List.of("resource", "batch"),
                                "exporters", List.of("otlphttp/loki"))));
        assertThat(configuration.get("exporters"))
                .isEqualTo(Map.of(
                        "otlphttp/tempo", Map.of("endpoint", "http://tempo:4318"),
                        "otlphttp/loki", Map.of("endpoint", "http://loki:3100/otlp")));
    }

    @SuppressWarnings("unchecked")
    @Test
    void theCollectorReadsTheActiveLogFileOfEveryServiceAndPersistsItsOffsets() throws IOException {
        Map<String, Object> configuration = yamlOf(INFRA.resolve("observability/otel-collector/config.yaml"));
        Map<String, Object> filelog =
                (Map<String, Object>) ((Map<String, Object>) configuration.get("receivers")).get("filelog");

        assertThat(filelog.get("include")).isEqualTo(List.of("/var/log/sagapay/*/*.log"));
        assertThat(filelog.get("storage")).isEqualTo("file_storage");
        assertThat(((Map<String, Object>) configuration.get("extensions")).get("file_storage"))
                .isEqualTo(Map.of("directory", "/var/lib/otelcol/storage"));
        assertThat(((Map<String, Object>) configuration.get("service")).get("extensions"))
                .isEqualTo(List.of("file_storage"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void theCollectorLabelsLogsWithTheServiceAndTheEnvironmentOnly() throws IOException {
        Map<String, Object> configuration = yamlOf(INFRA.resolve("observability/otel-collector/config.yaml"));
        Map<String, Object> resource =
                (Map<String, Object>) ((Map<String, Object>) configuration.get("processors")).get("resource");

        assertThat(resource.get("attributes"))
                .isEqualTo(List.of(Map.of("key", "deployment.environment.name", "value", "local", "action", "upsert")));
        assertThat(((Map<String, Object>) ((Map<String, Object>) configuration.get("receivers")).get("filelog"))
                        .get("operators"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .contains(Map.of("type", "move", "from", "attributes.service", "to", "resource[\"service.name\"]"));
    }

    @Test
    void lokiAndTempoKeepTheirDataInNamedVolumesOfTheirOwnUser() throws IOException {
        Map<String, Map<String, Object>> services = servicesOfCompose();

        assertThat(services.get("loki").get("volumes"))
                .isEqualTo(List.of("./observability/loki/loki.yaml:/etc/loki/loki.yaml:ro", "loki-data:/loki"));
        assertThat(services.get("tempo").get("volumes"))
                .isEqualTo(
                        List.of("./observability/tempo/tempo.yaml:/etc/tempo/tempo.yaml:ro", "tempo-data:/var/tempo"));
    }

    @SuppressWarnings("unchecked")
    @ParameterizedTest(name = "{0} is probed with wget, the image having no shell at /bin/sh")
    @CsvSource({"tempo,3200", "loki,3100"})
    void tempoAndLokiAreProbedOnTheirReadyEndpointWithoutAShell(String service, int port) throws IOException {
        Map<String, Object> healthcheck =
                (Map<String, Object>) servicesOfCompose().get(service).get("healthcheck");

        assertThat(healthcheck.get("test"))
                .isEqualTo(List.of("CMD", "wget", "-q", "-O", "/dev/null", "http://localhost:" + port + "/ready"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void grafanaProvisionsTempoWithItsLogsAndLokiWithItsTraces() throws IOException {
        Map<String, Object> tempo = ((List<Map<String, Object>>)
                        yamlOf(GRAFANA.resolve("provisioning/datasources/tempo.yml"))
                                .get("datasources"))
                .getFirst();
        Map<String, Object> loki = ((List<Map<String, Object>>)
                        yamlOf(GRAFANA.resolve("provisioning/datasources/loki.yml"))
                                .get("datasources"))
                .getFirst();

        assertThat(tempo)
                .isEqualTo(Map.of(
                        "name", "Tempo",
                        "uid", "tempo",
                        "type", "tempo",
                        "access", "proxy",
                        "url", "http://tempo:3200",
                        "editable", false,
                        "jsonData",
                                Map.of(
                                        "tracesToLogsV2",
                                        Map.of(
                                                "datasourceUid", "loki",
                                                "customQuery", true,
                                                "query", "{service_name=~\".+\"} | trace_id=\"${__trace.traceId}\""))));
        assertThat(loki)
                .isEqualTo(Map.of(
                        "name", "Loki",
                        "uid", "loki",
                        "type", "loki",
                        "access", "proxy",
                        "url", "http://loki:3100",
                        "editable", false,
                        "jsonData",
                                Map.of(
                                        "derivedFields",
                                        List.of(Map.of(
                                                "name", "TraceID",
                                                "matcherType", "label",
                                                "matcherRegex", "trace_id",
                                                "url", "${__value.raw}",
                                                "datasourceUid", "tempo")))));
    }

    @SuppressWarnings("unchecked")
    @Test
    void prometheusScrapesEveryServiceOnItsManagementPathWithTheScraperCredential() throws IOException {
        Map<String, Object> configuration = yamlOf(PROMETHEUS.resolve("prometheus.yml"));
        List<Map<String, Object>> jobs = (List<Map<String, Object>>) configuration.get("scrape_configs");

        assertThat(jobs.stream().filter(job -> job.containsKey("basic_auth")))
                .extracting(job -> job.get("job_name"), job -> job.get("metrics_path"), job -> job.get("basic_auth"))
                .containsExactlyInAnyOrder(
                        tuple("api-gateway", "/actuator/prometheus", scraperCredential()),
                        tuple("ledger-accounts-service", "/actuator/prometheus", scraperCredential()),
                        tuple("transfer-orchestrator", "/actuator/prometheus", scraperCredential()),
                        tuple("fraud-detection-service", "/actuator/prometheus", scraperCredential()));
    }

    @SuppressWarnings("unchecked")
    @Test
    void prometheusScrapesTheServicesKafkaConnectAndTheExporters() throws IOException {
        Map<String, Object> configuration = yamlOf(PROMETHEUS.resolve("prometheus.yml"));
        List<Map<String, Object>> jobs = (List<Map<String, Object>>) configuration.get("scrape_configs");

        assertThat(targetsOf(jobs))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "api-gateway", List.of("api-gateway:9080"),
                        "ledger-accounts-service", List.of("ledger-accounts-service:9081"),
                        "transfer-orchestrator", List.of("transfer-orchestrator:9082"),
                        "fraud-detection-service", List.of("fraud-detection-service:9083"),
                        "kafka-exporter", List.of("kafka-exporter:9308"),
                        "kafka-connect", List.of("kafka-connect:9404"),
                        "postgres-orchestrator", List.of("postgres-orchestrator-exporter:9187"),
                        "postgres-fraud", List.of("postgres-fraud-exporter:9187")));
    }

    @Test
    void kafkaConnectIsBuiltWithItsMetricsAndPublishesNoPort() throws IOException {
        Map<String, Object> connect = servicesOfCompose().get("kafka-connect");

        assertThat(connect.get("build"))
                .isEqualTo(Map.of(
                        "context",
                        "./debezium",
                        "args",
                        Map.of("DEBEZIUM_IMAGE", "quay.io/debezium/connect:3.7.1.Final")));
        assertThat(connect).doesNotContainKeys("image", "ports");
    }

    @Test
    void theMonitoringRoleIsCreatedInBothDatabasesOnceTheyAnswer() throws IOException {
        Map<String, Object> init = servicesOfCompose().get("outbox-monitor-init");

        assertThat(init.get("depends_on"))
                .isEqualTo(Map.of(
                        "postgres-orchestrator", Map.of("condition", "service_healthy"),
                        "postgres-fraud", Map.of("condition", "service_healthy")));
    }

    @Test
    void theMonitoringRoleIsCreatedByTheScriptOfTheStackWithTheOwnerOfTheDatabases() throws IOException {
        Map<String, Object> init = servicesOfCompose().get("outbox-monitor-init");

        assertThat(environmentOf(init)).isEqualTo(Map.of("PGUSER", "${SAGAPAY_DB_USERNAME:-sagapay}"));
        assertThat(init.get("secrets"))
                .isEqualTo(List.of(
                        "orchestrator_db_password",
                        "fraud_db_password",
                        "orchestrator_outbox_monitor_password",
                        "fraud_outbox_monitor_password"));
        assertThat(init.get("command"))
                .isEqualTo(List.of(
                        "sh",
                        "-c",
                        "PGHOST=postgres-orchestrator PGDATABASE=orchestrator_svc"
                                + " sh /monitoring/create-outbox-monitor.sh orchestrator &&"
                                + " PGHOST=postgres-fraud PGDATABASE=fraud_svc"
                                + " sh /monitoring/create-outbox-monitor.sh fraud"));
        assertThat(init.get("volumes")).isEqualTo(List.of("./observability/postgres-exporter:/monitoring:ro"));
    }

    @Test
    void theEnvExampleDeclaresAnEmptyMonitorPasswordForEachOutbox() throws IOException {
        assertThat(Files.readAllLines(INFRA.getParent().resolve(".env.example")))
                .contains("ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD=", "FRAUD_OUTBOX_MONITOR_PASSWORD=");
    }

    @ParameterizedTest(name = "{0} reads {1} with the monitoring role once it exists, and publishes no port")
    @CsvSource({
        "postgres-orchestrator-exporter, postgres-orchestrator:5432/orchestrator_svc?sslmode=disable,"
                + " orchestrator_outbox_monitor, orchestrator_outbox_monitor_password",
        "postgres-fraud-exporter, postgres-fraud:5432/fraud_svc?sslmode=disable,"
                + " fraud_outbox_monitor, fraud_outbox_monitor_password"
    })
    void eachDatabaseHasAnExporterThatReadsItWithItsMonitoringRole(
            String service, String database, String role, String secret) throws IOException {
        Map<String, Object> exporter = servicesOfCompose().get(service);

        assertThat(exporter.get("command")).isEqualTo(List.of("--datasource.uri=" + database));
        assertThat(environmentOf(exporter))
                .isEqualTo(Map.of("DATA_SOURCE_USER", role, "DATA_SOURCE_PASS_FILE", "/run/secrets/" + secret));
        assertThat(exporter.get("secrets")).isEqualTo(List.of(secret));
        assertThat(exporter.get("depends_on"))
                .isEqualTo(Map.of("outbox-monitor-init", Map.of("condition", "service_completed_successfully")));
        assertThat(exporter).doesNotContainKey("ports");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> targetsOf(List<Map<String, Object>> jobs) {
        Map<String, List<String>> targets = new HashMap<>();
        for (Map<String, Object> job : jobs) {
            List<Map<String, Object>> groups = (List<Map<String, Object>>) job.get("static_configs");
            targets.put(
                    (String) job.get("job_name"),
                    groups.stream()
                            .flatMap(group -> ((List<String>) group.get("targets")).stream())
                            .toList());
        }
        return targets;
    }

    private static Map<String, String> scraperCredential() {
        return Map.of(
                "username_file", "/etc/prometheus/scraper_username",
                "password_file", "/run/secrets/scraper_password");
    }

    @SuppressWarnings("unchecked")
    @Test
    void prometheusReadsTheScraperCredentialFromFilesComposeMakesOfTheScraperVariables() throws IOException {
        Map<String, Object> compose = yamlOf(INFRA.resolve("docker-compose.yml"));
        Map<String, Object> prometheus = servicesOfCompose().get("prometheus");

        assertThat(prometheus.get("configs"))
                .isEqualTo(List.of(Map.of("source", "scraper_username", "target", "/etc/prometheus/scraper_username")));
        assertThat(prometheus.get("secrets")).isEqualTo(List.of("scraper_password"));
        assertThat(((Map<String, Object>) compose.get("configs")).get("scraper_username"))
                .isEqualTo(Map.of("content", "${SCRAPER_USERNAME:-scraper}"));
        assertThat(((Map<String, Object>) compose.get("secrets")).get("scraper_password"))
                .isEqualTo(Map.of("environment", "SCRAPER_PASSWORD"));
        assertThat(prometheus).doesNotContainKeys("environment", "entrypoint", "command");
    }

    @SuppressWarnings("unchecked")
    @Test
    void grafanaProvisionsPrometheusAsItsDefaultDataSource() throws IOException {
        Map<String, Object> provisioning = yamlOf(GRAFANA.resolve("provisioning/datasources/prometheus.yml"));

        assertThat((List<Map<String, Object>>) provisioning.get("datasources"))
                .containsExactly(Map.of(
                        "name", "Prometheus",
                        "uid", "prometheus",
                        "type", "prometheus",
                        "access", "proxy",
                        "url", "http://prometheus:9090",
                        "isDefault", true,
                        "editable", false));
    }

    @SuppressWarnings("unchecked")
    @Test
    void grafanaLoadsItsDashboardsFromTheMountedFolder() throws IOException {
        Map<String, Object> provisioning = yamlOf(GRAFANA.resolve("provisioning/dashboards/dashboards.yml"));
        Map<String, Object> provider = ((List<Map<String, Object>>) provisioning.get("providers")).getFirst();

        assertThat(provider.get("options")).isEqualTo(Map.of("path", "/var/lib/grafana/dashboards"));
        assertThat(servicesOfCompose().get("grafana").get("volumes"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .contains(
                        "./observability/grafana/provisioning:/etc/grafana/provisioning:ro",
                        "./observability/grafana/dashboards:/var/lib/grafana/dashboards:ro");
    }

    @ParameterizedTest(name = "the dashboard {0} is titled {1}")
    @CsvSource({
        "services,Services",
        "saga,Saga",
        "kafka-lag,Kafka lag",
        "ledger-balance,Ledger balance",
        "outbox,Outbox"
    })
    void grafanaProvisionsOneDashboardPerView(String file, String title) throws IOException {
        JsonNode dashboard = dashboardOf(file);

        assertThat(dashboard.get("uid").asString()).isEqualTo(file);
        assertThat(dashboard.get("title").asString()).isEqualTo(title);
        assertThat(dashboard.get("panels")).isNotEmpty();
    }

    @Test
    void everyDashboardReadsThePrometheusDataSourceByItsProvisionedUid() throws IOException {
        List<JsonNode> sources = Stream.of("services", "saga", "kafka-lag", "ledger-balance", "outbox")
                .flatMap(file -> dashboardOf(file).get("panels").valueStream())
                .flatMap(panel -> Stream.concat(
                        Stream.of(panel.get("datasource")),
                        panel.get("targets").valueStream().map(target -> target.get("datasource"))))
                .toList();

        assertThat(sources)
                .isNotEmpty()
                .allSatisfy(source -> assertThat(source.get("uid").asString()).isEqualTo("prometheus"));
    }

    @Test
    void theKafkaLagViewShowsTheLagOfTheFraudConsumerAndOfEveryConsumerGroup() throws IOException {
        assertThat(expressionsOf("kafka-lag"))
                .containsExactly(
                        "sum by (topic) (kafka_consumergroup_lag{consumergroup=\"fraud-screening\"})",
                        "sum by (consumergroup, topic) (kafka_consumergroup_lag)");
    }

    @Test
    void theLedgerBalanceViewShowsTheBalanceGaugeAndTheStateOfTheLedgerTarget() throws IOException {
        assertThat(expressionsOf("ledger-balance"))
                .containsExactly("balance_accounts", "up{job=\"ledger-accounts-service\"}");
    }

    @Test
    void theServicesViewShowsTargetStateRequestRateErrorRateAndHeap() throws IOException {
        assertThat(expressionsOf("services"))
                .containsExactly(
                        "up{job!~\"kafka-exporter|kafka-connect|postgres-.*\"}",
                        "sum by (application) (rate(http_server_requests_seconds_count[1m]))",
                        "sum by (application) (rate(http_server_requests_seconds_count{status=~\"5..\"}[1m]))",
                        "sum by (application) (jvm_memory_used_bytes{area=\"heap\"})");
    }

    @Test
    void theSagaViewShowsShortenedWindowsTheOrchestratorRequestsAndTheTransfersWaitingAndSettled() throws IOException {
        assertThat(expressionsOf("saga"))
                .containsExactly(
                        "increase(confirmation_window_shortened_total[15m])",
                        "sum by (status) (rate(http_server_requests_seconds_count{application=\"transfer-orchestrator\"}[1m]))",
                        "sum(rate(http_server_requests_seconds_sum{application=\"transfer-orchestrator\"}[1m])) / sum(rate(http_server_requests_seconds_count{application=\"transfer-orchestrator\"}[1m]))",
                        "max by (status) (transfer_unsettled{application=\"transfer-orchestrator\"})",
                        "sum by (outcome) (rate(transfer_settled_total{application=\"transfer-orchestrator\"}[1m]))");
    }

    @Test
    void theOutboxViewShowsTheStateOfTheConnectorsAndTheirTasksTheRetainedLogAndTheDelay() throws IOException {
        assertThat(expressionsOf("outbox"))
                .containsExactly(
                        "kafka_connect_connector_status",
                        "kafka_connect_connector_task_status",
                        "pg_replication_slots_pg_wal_lsn_diff",
                        "debezium_metrics_milliseconds_behind_source");
    }

    private static List<String> expressionsOf(String view) {
        return dashboardOf(view)
                .get("panels")
                .valueStream()
                .flatMap(panel -> panel.get("targets").valueStream())
                .map(target -> target.get("expr").asString())
                .toList();
    }

    @ParameterizedTest(name = "grafana refuses to start with a secret file that is {0}")
    @ValueSource(strings = {"missing", "empty"})
    void grafanaRefusesToStartWithoutAnAdminPassword(String state, @TempDir Path secrets) throws Exception {
        Path secret = secrets.resolve("grafana_admin_password");
        if (state.equals("empty")) {
            Files.createFile(secret);
        }

        assertThat(runGrafanaStartCommand(secret))
                .isEqualTo(new StartResult(1, "", "set GRAFANA_ADMIN_PASSWORD in .env\n"));
    }

    @Test
    void grafanaStartsWithAnAdminPassword(@TempDir Path secrets) throws Exception {
        Path secret = Files.writeString(secrets.resolve("grafana_admin_password"), "admin-password");

        assertThat(runGrafanaStartCommand(secret)).isEqualTo(new StartResult(0, "grafana started\n", ""));
    }

    private record StartResult(int status, String output, String errors) {}

    /** The shipped command, on a secret file of the test, with an echo in place of Grafana's start script. */
    private static StartResult runGrafanaStartCommand(Path secret) throws IOException, InterruptedException {
        Map<String, Object> grafana = servicesOfCompose().get("grafana");
        assertThat(grafana.get("environment"))
                .isEqualTo(Map.of(
                        "GF_SECURITY_ADMIN_PASSWORD__FILE", "/run/secrets/grafana_admin_password",
                        "GF_AUTH_ANONYMOUS_ENABLED", "true",
                        "GF_AUTH_ANONYMOUS_ORG_ROLE", "Viewer",
                        "GF_ANALYTICS_REPORTING_ENABLED", "false"));
        assertThat(grafana.get("entrypoint")).isEqualTo(List.of("/bin/sh", "-c"));
        String command = """
                [ -s /run/secrets/grafana_admin_password ] || { echo "set GRAFANA_ADMIN_PASSWORD in .env" >&2; exit 1; }
                exec /run.sh
                """;
        assertThat(grafana.get("command")).isEqualTo(List.of(command));

        String script = command.replace("/run/secrets/grafana_admin_password", secret.toString())
                .replace("/run.sh", "echo grafana started");
        Process process = new ProcessBuilder("/bin/sh", "-c", script).start();
        String output = new String(process.getInputStream().readAllBytes());
        String errors = new String(process.getErrorStream().readAllBytes());
        return new StartResult(process.waitFor(), output, errors);
    }

    @Test
    void theEnvExampleDeclaresAnEmptyGrafanaAdminPassword() throws IOException {
        assertThat(Files.readAllLines(INFRA.getParent().resolve(".env.example")))
                .contains("GRAFANA_ADMIN_PASSWORD=");
    }

    private static JsonNode dashboardOf(String file) {
        return JsonMapper.builder()
                .build()
                .readTree(GRAFANA.resolve("dashboards/" + file + ".json").toFile());
    }
}
