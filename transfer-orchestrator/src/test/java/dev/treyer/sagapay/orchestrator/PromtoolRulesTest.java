package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs promtool, from the Prometheus image the compose file uses, on the alert rules and their tests. */
class PromtoolRulesTest {

    private static final Path PROMETHEUS =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/observability/prometheus");

    private static final DockerImageName PROMETHEUS_IMAGE = DockerImageName.parse("prom/prometheus:v3.5.0");

    private static String runPromtool(String... arguments) throws IOException {
        try (GenericContainer<?> promtool = new GenericContainer<>(PROMETHEUS_IMAGE)
                .withCreateContainerCmdModifier(command -> command.withEntrypoint("promtool"))
                .withCopyToContainer(
                        Transferable.of(Files.readAllBytes(PROMETHEUS.resolve("alerts.yml"))), "/rules/alerts.yml")
                .withCopyToContainer(
                        Transferable.of(Files.readAllBytes(PROMETHEUS.resolve("alerts.test.yml"))),
                        "/rules/alerts.test.yml")
                .withWorkingDirectory("/rules")
                .withCommand(arguments)
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(2)))) {
            promtool.start();
            return promtool.getLogs();
        }
    }

    @Test
    void theAlertRulesPassPromtoolCheckRules() throws IOException {
        assertThat(runPromtool("check", "rules", "alerts.yml"))
                .isEqualTo("Checking alerts.yml\n  SUCCESS: 7 rules found\n\n");
    }

    @Test
    void theAlertRulesPassTheirPromtoolTests() throws IOException {
        assertThat(runPromtool("test", "rules", "alerts.test.yml")).isEqualTo("  SUCCESS\n\n");
    }

    @Test
    void everyAlertHasATestCase() throws IOException {
        assertThat(alertNamesOfTestCases()).containsExactlyInAnyOrderElementsOf(alertNamesOfRules());
    }

    @Test
    void theRulesDeclareExactlyTheseAlertsWithTheirThresholds() throws IOException {
        assertThat(alertsOfRules())
                .containsExactly(
                        Map.of(
                                "alert",
                                "ConfirmationWindowShortened",
                                "expr",
                                "increase(confirmation_window_shortened_total[15m]) > 0",
                                "for",
                                ""),
                        Map.of(
                                "alert",
                                "GatewayCircuitBreakerOpen",
                                "expr",
                                "resilience4j_circuitbreaker_state{application=\"api-gateway\",state=\"closed\"} == 0",
                                "for",
                                "2m"),
                        Map.of(
                                "alert",
                                "OutboxConnectorNotRunning",
                                "expr",
                                "(label_replace(vector(1), \"connector\", \"fraud-outbox\", \"\", \"\")"
                                        + " or label_replace(vector(1), \"connector\", \"orchestrator-outbox\", \"\", \"\"))"
                                        + " unless on (connector)"
                                        + " (kafka_connect_connector_task_status{status=\"running\"}"
                                        + " and on (connector) kafka_connect_connector_status{status=\"running\"})",
                                "for",
                                ""),
                        Map.of(
                                "alert",
                                "ReplicationSlotLogRetained",
                                "expr",
                                "pg_replication_slots_pg_wal_lsn_diff > 512 * 1024 * 1024",
                                "for",
                                ""),
                        Map.of(
                                "alert",
                                "ReplicationSlotNotReported",
                                "expr",
                                "(label_replace(vector(1), \"database\", \"fraud_svc\", \"\", \"\")"
                                        + " or label_replace(vector(1), \"database\", \"orchestrator_svc\", \"\", \"\"))"
                                        + " unless on (database) pg_replication_slots_pg_wal_lsn_diff",
                                "for",
                                ""),
                        Map.of(
                                "alert",
                                "GatewayUserLimitUnavailable",
                                "expr",
                                "increase(ratelimit_check_skipped_total[1m]) > 0",
                                "for",
                                ""),
                        Map.of(
                                "alert",
                                "CertificateExpiringSoon",
                                "expr",
                                "ssl_chain_expiry_seconds{source=\"keystore\"} < 30 * 86400"
                                        + " or ssl_chain_expiry_seconds{source=\"truststore\"} < 365 * 86400",
                                "for",
                                ""));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rulesOfFile() throws IOException {
        try (Reader reader = Files.newBufferedReader(PROMETHEUS.resolve("alerts.yml"))) {
            Map<String, Object> file = new Yaml().load(reader);
            return ((List<Map<String, Object>>) file.get("groups"))
                    .stream()
                            .flatMap(group -> ((List<Map<String, Object>>) group.get("rules")).stream())
                            .toList();
        }
    }

    private static List<Map<String, Object>> alertsOfRules() throws IOException {
        return rulesOfFile().stream()
                .map(rule -> Map.<String, Object>of(
                        "alert", rule.get("alert"), "expr", rule.get("expr"), "for", rule.getOrDefault("for", "")))
                .toList();
    }

    private static List<Object> alertNamesOfRules() throws IOException {
        return rulesOfFile().stream().map(rule -> rule.get("alert")).toList();
    }

    @SuppressWarnings("unchecked")
    private static Set<Object> alertNamesOfTestCases() throws IOException {
        try (Reader reader = Files.newBufferedReader(PROMETHEUS.resolve("alerts.test.yml"))) {
            Map<String, Object> file = new Yaml().load(reader);
            return ((List<Map<String, Object>>) file.get("tests"))
                    .stream()
                            .flatMap(test -> ((List<Map<String, Object>>) test.get("alert_rule_test")).stream())
                            .map(ruleTest -> ruleTest.get("alertname"))
                            .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        }
    }
}
