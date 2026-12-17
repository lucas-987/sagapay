package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    private static final Set<String> OBSERVABILITY_SERVICES = Set.of("prometheus", "kafka-exporter", "grafana");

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
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().put("SCRAPER_PASSWORD", "any");
        builder.environment().put("ORCHESTRATOR_CLIENT_SECRET", "any");
        Process process = builder.start();
        String services = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).isZero();
        return new TreeSet<>(List.of(services.split("\\R")));
    }

    @Test
    void aPlainUpStartsNoObservabilityService() throws Exception {
        assertThat(servicesStartedBy()).doesNotContainAnyElementsOf(OBSERVABILITY_SERVICES);
    }

    @Test
    void theObservabilityProfileAddsPrometheusTheKafkaExporterAndGrafana() throws Exception {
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

    @SuppressWarnings("unchecked")
    @Test
    void prometheusScrapesEveryServiceOnItsManagementPathWithTheScraperCredential() throws IOException {
        Map<String, Object> configuration = yamlOf(PROMETHEUS.resolve("prometheus.yml"));
        List<Map<String, Object>> jobs = (List<Map<String, Object>>) configuration.get("scrape_configs");

        assertThat(jobs.stream().filter(job -> !job.get("job_name").equals("kafka-exporter")))
                .extracting(job -> job.get("job_name"), job -> job.get("metrics_path"), job -> job.get("basic_auth"))
                .containsExactlyInAnyOrder(
                        tuple("api-gateway", "/actuator/prometheus", scraperCredential()),
                        tuple("ledger-accounts-service", "/actuator/prometheus", scraperCredential()),
                        tuple("transfer-orchestrator", "/actuator/prometheus", scraperCredential()),
                        tuple("fraud-detection-service", "/actuator/prometheus", scraperCredential()));
    }

    @SuppressWarnings("unchecked")
    @Test
    void prometheusScrapesTheManagementPortOfEveryServiceAndTheKafkaExporter() throws IOException {
        Map<String, Object> configuration = yamlOf(PROMETHEUS.resolve("prometheus.yml"));
        List<Map<String, Object>> jobs = (List<Map<String, Object>>) configuration.get("scrape_configs");

        assertThat(targetsOf(jobs))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "api-gateway", List.of("api-gateway:9080"),
                        "ledger-accounts-service", List.of("ledger-accounts-service:9081"),
                        "transfer-orchestrator", List.of("transfer-orchestrator:9082"),
                        "fraud-detection-service", List.of("fraud-detection-service:9083"),
                        "kafka-exporter", List.of("kafka-exporter:9308")));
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
        return Map.of("username_file", "/tmp/scraper_username", "password_file", "/tmp/scraper_password");
    }

    @Test
    void prometheusWritesTheCredentialFilesFromTheScraperVariablesTheServicesRead() throws IOException {
        Map<String, Object> prometheus = servicesOfCompose().get("prometheus");

        assertThat(prometheus.get("environment"))
                .isEqualTo(Map.of(
                        "SCRAPER_USERNAME", "${SCRAPER_USERNAME:-scraper}",
                        "SCRAPER_PASSWORD", "${SCRAPER_PASSWORD:?set SCRAPER_PASSWORD in .env}"));
        assertThat(prometheus.get("entrypoint")).isEqualTo(List.of("/bin/sh", "-c"));
        assertThat(prometheus.get("command")).isEqualTo(List.of("""
                        printf '%s' "$$SCRAPER_USERNAME" > /tmp/scraper_username
                        printf '%s' "$$SCRAPER_PASSWORD" > /tmp/scraper_password
                        exec /bin/prometheus --config.file=/etc/prometheus/prometheus.yml --storage.tsdb.path=/prometheus
                        """));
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
        "outbox,Outbox",
        "kafka-lag,Kafka lag",
        "ledger-balance,Ledger balance"
    })
    void grafanaProvisionsOneDashboardPerView(String file, String title) throws IOException {
        JsonNode dashboard = dashboardOf(file);

        assertThat(dashboard.get("uid").asString()).isEqualTo(file);
        assertThat(dashboard.get("title").asString()).isEqualTo(title);
        assertThat(dashboard.get("panels")).isNotEmpty();
    }

    @Test
    void everyDashboardReadsThePrometheusDataSourceByItsProvisionedUid() throws IOException {
        List<JsonNode> sources = Stream.of("services", "saga", "outbox", "kafka-lag", "ledger-balance")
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
                        "up{job!=\"kafka-exporter\"}",
                        "sum by (application) (rate(http_server_requests_seconds_count[1m]))",
                        "sum by (application) (rate(http_server_requests_seconds_count{status=~\"5..\"}[1m]))",
                        "sum by (application) (jvm_memory_used_bytes{area=\"heap\"})");
    }

    @Test
    void theSagaViewShowsShortenedWindowsAndTheOrchestratorRequestsByStatusAndAverageDuration() throws IOException {
        assertThat(expressionsOf("saga"))
                .containsExactly(
                        "increase(confirmation_window_shortened_total[15m])",
                        "sum by (status) (rate(http_server_requests_seconds_count{application=\"transfer-orchestrator\"}[1m]))",
                        "sum(rate(http_server_requests_seconds_sum{application=\"transfer-orchestrator\"}[1m])) / sum(rate(http_server_requests_seconds_count{application=\"transfer-orchestrator\"}[1m]))");
    }

    @Test
    void theOutboxViewShowsTheAgeOfTheOldestEventAndTheQuarantinedKeys() throws IOException {
        assertThat(expressionsOf("outbox"))
                .containsExactly("outbox_oldest_unpublished_age_seconds", "outbox_quarantined_keys");
    }

    private static List<String> expressionsOf(String view) {
        return dashboardOf(view)
                .get("panels")
                .valueStream()
                .flatMap(panel -> panel.get("targets").valueStream())
                .map(target -> target.get("expr").asString())
                .toList();
    }

    @Test
    void grafanaRefusesToStartWithoutAnAdminPassword() throws Exception {
        Map<String, Object> grafana = servicesOfCompose().get("grafana");
        List<?> command = (List<?>) grafana.get("command");

        assertThat(grafana.get("environment"))
                .isEqualTo(Map.of(
                        "GRAFANA_ADMIN_PASSWORD", "${GRAFANA_ADMIN_PASSWORD:-}",
                        "GF_AUTH_ANONYMOUS_ENABLED", "true",
                        "GF_AUTH_ANONYMOUS_ORG_ROLE", "Viewer",
                        "GF_ANALYTICS_REPORTING_ENABLED", "false"));
        assertThat(grafana.get("entrypoint")).isEqualTo(List.of("/bin/sh", "-c"));
        assertThat(command).hasSize(1);

        ProcessBuilder builder = new ProcessBuilder("/bin/sh", "-c", ((String) command.getFirst()).replace("$$", "$"));
        builder.environment().put("GRAFANA_ADMIN_PASSWORD", "");
        Process process = builder.start();
        String refusal = new String(process.getErrorStream().readAllBytes());

        assertThat(process.waitFor()).isEqualTo(1);
        assertThat(refusal).isEqualTo("set GRAFANA_ADMIN_PASSWORD in .env\n");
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
