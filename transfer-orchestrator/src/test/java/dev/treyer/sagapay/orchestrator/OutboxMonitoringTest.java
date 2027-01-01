package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The signals that watch the publication of both outboxes, taken from the deployment's own files:
 * Kafka Connect built from its Dockerfile with both connectors, the two databases with their
 * exporters, and a Prometheus that reads the scrape configuration and the alert rules of the stack.
 */
class OutboxMonitoringTest {

    private static final Path INFRA = Path.of("../infra");
    private static final String MONITOR_PASSWORD = "monitor-secret";
    private static final String CONNECTOR_PASSWORD = "connector-secret";
    private static final String CONNECTOR_DOWN = "OutboxConnectorNotRunning";
    private static final String LOG_RETAINED = "ReplicationSlotLogRetained";
    private static final String SLOT_NOT_REPORTED = "ReplicationSlotNotReported";
    private static final Duration PATIENCE = Duration.ofMinutes(3);

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final List<GenericContainer<?>> CONTAINERS = new ArrayList<>();

    private static Network network;
    private static PostgreSQLContainer orchestratorDatabase;
    private static PostgreSQLContainer fraudDatabase;
    private static GenericContainer<?> connect;
    private static GenericContainer<?> prometheus;
    private static final Map<String, GenericContainer<?>> EXPORTERS = new LinkedHashMap<>();

    @BeforeAll
    static void startTheWatchedStack() throws Exception {
        network = Network.newNetwork();
        start(new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"))
                .withNetwork(network)
                .withListener("kafka:19092"));
        orchestratorDatabase = startDatabase("orchestrator");
        fraudDatabase = startDatabase("fraud");

        Map<String, Object> worker = composeServiceOf("kafka-connect");
        connect = new GenericContainer<>(new ImageFromDockerfile()
                        .withFileFromPath(".", INFRA.resolve("debezium"))
                        .withBuildArg("DEBEZIUM_IMAGE", (String)
                                ((Map<?, ?>) ((Map<?, ?>) worker.get("build")).get("args")).get("DEBEZIUM_IMAGE")))
                .withNetwork(network)
                .withNetworkAliases("kafka-connect")
                .withExposedPorts(8083)
                .waitingFor(Wait.forHttp("/connectors").forPort(8083));
        environmentOf(worker).forEach((name, value) -> connect.withEnv(name, String.valueOf(value)));
        connect.withEnv("BOOTSTRAP_SERVERS", "kafka:19092")
                .withCopyToContainer(
                        Transferable.of(CONNECTOR_PASSWORD), "/run/secrets/orchestrator_connector_password")
                .withCopyToContainer(Transferable.of(CONNECTOR_PASSWORD), "/run/secrets/fraud_connector_password");
        start(connect);
        register("orchestrator-outbox");
        register("fraud-outbox");

        startExporter("postgres-orchestrator-exporter");
        startExporter("postgres-fraud-exporter");

        prometheus = new GenericContainer<>(DockerImageName.parse(
                        (String) composeServiceOf("prometheus").get("image")))
                .withNetwork(network)
                .withExposedPorts(9090)
                // Scraped less often than evaluated: an exporter that cannot log in takes seconds to answer, and
                // its scrape has to end within the interval.
                .withCopyToContainer(
                        copyReplacing(
                                INFRA.resolve("observability/prometheus/prometheus.yml"),
                                Map.of(
                                        "scrape_interval: 15s", "scrape_interval: 5s",
                                        "evaluation_interval: 15s", "evaluation_interval: 1s")),
                        "/etc/prometheus/prometheus.yml")
                .withCopyToContainer(
                        copyReplacing(
                                INFRA.resolve("observability/prometheus/alerts.yml"),
                                Map.of("> 512 * 1024 * 1024", "> 32 * 1024 * 1024")),
                        "/etc/prometheus/alerts.yml")
                .waitingFor(Wait.forHttp("/-/ready").forPort(9090));
        start(prometheus);
    }

    @AfterAll
    static void stopTheWatchedStack() {
        CONTAINERS.reversed().forEach(GenericContainer::stop);
        if (network != null) {
            network.close();
        }
    }

    @BeforeEach
    void everyConnectorRunsAndNoAlertFires() {
        await().atMost(PATIENCE).ignoreExceptions().untilAsserted(() -> {
            assertThat(query("kafka_connect_connector_task_status{status=\"running\"}"))
                    .hasSize(2);
            assertThat(query("pg_replication_slots_pg_wal_lsn_diff")).hasSize(2);
            assertThat(firing(CONNECTOR_DOWN, "connector")).isEmpty();
            assertThat(firing(LOG_RETAINED, "database")).isEmpty();
            assertThat(firing(SLOT_NOT_REPORTED, "database")).isEmpty();
        });
    }

    @ParameterizedTest(name = "a {2} {0} raises the alert that names it, which ends once it is resumed")
    @CsvSource({"orchestrator-outbox, stop, stopped", "fraud-outbox, pause, paused"})
    void aConnectorThatNoLongerRunsItsTaskRaisesAnAlertUntilItWorksAgain(String connector, String action, String state)
            throws Exception {
        callConnect("PUT", "/connectors/" + connector + "/" + action);
        try {
            await().atMost(PATIENCE)
                    .untilAsserted(() ->
                            assertThat(firing(CONNECTOR_DOWN, "connector")).containsExactly(connector));
        } finally {
            callConnect("PUT", "/connectors/" + connector + "/resume");
        }

        await().atMost(PATIENCE)
                .untilAsserted(
                        () -> assertThat(firing(CONNECTOR_DOWN, "connector")).isEmpty());
    }

    @ParameterizedTest(name = "a slot of {1} that retains too much log raises an alert until {0} works again")
    @CsvSource({"orchestrator-outbox, orchestrator_svc", "fraud-outbox, fraud_svc"})
    void aSlotThatRetainsTooMuchLogRaisesAnAlertThatNamesItsDatabaseUntilTheConnectorWorksAgain(
            String connector, String database) throws Exception {
        PostgreSQLContainer postgres = database.equals("fraud_svc") ? fraudDatabase : orchestratorDatabase;
        callConnect("PUT", "/connectors/" + connector + "/stop");
        try {
            await().atMost(PATIENCE)
                    .untilAsserted(() ->
                            assertThat(firing(CONNECTOR_DOWN, "connector")).containsExactly(connector));
            writeLogSegments(postgres, 4);
            await().atMost(PATIENCE)
                    .untilAsserted(
                            () -> assertThat(firing(LOG_RETAINED, "database")).containsExactly(database));
        } finally {
            callConnect("PUT", "/connectors/" + connector + "/resume");
        }

        // Written to while waiting, as a service with traffic does: PostgreSQL releases the log of
        // a slot only while its database is written to, so an idle one would keep what the
        // connector has just caught up on.
        await().atMost(PATIENCE).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
            run(postgres, "psql -v ON_ERROR_STOP=1 -c 'INSERT INTO ballast VALUES (1)'");
            assertThat(firing(CONNECTOR_DOWN, "connector")).isEmpty();
            assertThat(firing(LOG_RETAINED, "database")).isEmpty();
        });
    }

    @ParameterizedTest(name = "a stopped {0} raises the alert that names {1}, which ends once it is back")
    @CsvSource({"postgres-orchestrator-exporter, orchestrator_svc", "postgres-fraud-exporter, fraud_svc"})
    void anExporterThatIsDownRaisesAnAlertThatNamesItsDatabaseUntilItIsBack(String service, String database) {
        GenericContainer<?> exporter = EXPORTERS.get(service);
        exporter.getDockerClient().stopContainerCmd(exporter.getContainerId()).exec();
        try {
            await().atMost(PATIENCE)
                    .untilAsserted(() ->
                            assertThat(firing(SLOT_NOT_REPORTED, "database")).containsExactly(database));
        } finally {
            exporter.getDockerClient()
                    .startContainerCmd(exporter.getContainerId())
                    .exec();
        }

        await().atMost(PATIENCE)
                .untilAsserted(
                        () -> assertThat(firing(SLOT_NOT_REPORTED, "database")).isEmpty());
    }

    @ParameterizedTest(name = "an exporter that cannot read {1} raises the alert that names it, until it can again")
    @CsvSource({"orchestrator, orchestrator_svc", "fraud, fraud_svc"})
    void anExporterThatReturnsNoSlotRaisesAnAlertThatNamesItsDatabaseUntilItReturnsOne(String service, String database)
            throws Exception {
        PostgreSQLContainer postgres = service.equals("fraud") ? fraudDatabase : orchestratorDatabase;
        run(
                postgres,
                "psql -v ON_ERROR_STOP=1 -c 'ALTER ROLE " + service
                        + "_outbox_monitor NOLOGIN' -c \"SELECT pg_terminate_backend(pid)"
                        + " FROM pg_stat_activity WHERE usename = '" + service + "_outbox_monitor'\"");
        try {
            // Together: while the sessions of the role are terminated, a scrape may fail, which raises the same
            // alert for another reason.
            await().atMost(PATIENCE).untilAsserted(() -> {
                assertThat(firing(SLOT_NOT_REPORTED, "database")).containsExactly(database);
                assertThat(query("up{job=\"postgres-" + service + "\"}"))
                        .extracting(sample -> sample.path("value").path(1).asString())
                        .containsExactly("1");
            });
        } finally {
            run(postgres, "psql -v ON_ERROR_STOP=1 -c 'ALTER ROLE " + service + "_outbox_monitor LOGIN'");
        }

        await().atMost(PATIENCE)
                .untilAsserted(
                        () -> assertThat(firing(SLOT_NOT_REPORTED, "database")).isEmpty());
    }

    @Test
    void theOutboxDashboardShowsTheThreeSignalsForBothConnectors() {
        JsonNode dashboard = JsonMapper.shared()
                .readTree(INFRA.resolve("observability/grafana/dashboards/outbox.json")
                        .toFile());
        Map<String, Set<String>> shown = new LinkedHashMap<>();
        dashboard.path("panels").valueStream().forEach(panel -> {
            String title = panel.path("title").asString();
            String legend = panel.path("targets").path(0).path("legendFormat").asString();
            String label = legend.substring(2, legend.indexOf("}}"));
            await().atMost(PATIENCE).untilAsserted(() -> {
                Set<String> values = query(
                                panel.path("targets").path(0).path("expr").asString())
                        .stream()
                        .map(sample -> sample.path("metric").path(label).asString())
                        .collect(Collectors.toCollection(TreeSet::new));
                assertThat(values).as(title).hasSize(2);
                shown.put(title, values);
            });
        });

        Set<String> connectors = Set.of("fraud-outbox", "orchestrator-outbox");
        assertThat(shown)
                .containsExactly(
                        Map.entry("State of the connectors", connectors),
                        Map.entry("State of their tasks", connectors),
                        Map.entry("Log retained by the replication slots", Set.of("fraud_svc", "orchestrator_svc")),
                        Map.entry("Delay of the connectors", Set.of("fraud", "orchestrator")));
    }

    @Test
    void theMonitoringRoleReadsNoTable() throws Exception {
        Container.ExecResult result = fraudDatabase.execInContainer(
                "sh",
                "-c",
                "PGPASSWORD=%s psql -h localhost -U fraud_outbox_monitor -d fraud_svc -c 'SELECT * FROM outbox'"
                        .formatted(MONITOR_PASSWORD));

        assertThat(result.getStderr()).isEqualTo("ERROR:  permission denied for table outbox\n");
    }

    @Test
    void aSecondDeploymentGivesTheMonitoringRoleItsNewPassword() throws Exception {
        String rotated = "rotated-password";
        try {
            Container.ExecResult result = createMonitoringRole(fraudDatabase, "fraud", rotated);
            assertThat(result.getExitCode()).as(result.getStderr()).isZero();

            assertThat(logInAsFraudMonitor(rotated).getStdout()).isEqualTo("1\n");
            assertThat(logInAsFraudMonitor(MONITOR_PASSWORD).getStderr())
                    .endsWith("FATAL:  password authentication failed for user \"fraud_outbox_monitor\"\n");
        } finally {
            createMonitoringRole(fraudDatabase, "fraud", MONITOR_PASSWORD);
        }
    }

    @ParameterizedTest(name = "[{0}] exits with status {1}")
    @CsvSource(delimiter = ';', textBlock = """
                    truncate -s 0 /run/secrets/orchestrator_outbox_monitor_password && sh /monitoring/create-outbox-monitor.sh orchestrator ; 1 ; set ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD in .env
                    truncate -s 0 /run/secrets/fraud_outbox_monitor_password && sh /monitoring/create-outbox-monitor.sh fraud ; 1 ; set FRAUD_OUTBOX_MONITOR_PASSWORD in .env
                    rm -f /run/secrets/orchestrator_outbox_monitor_password && sh /monitoring/create-outbox-monitor.sh orchestrator ; 1 ; set ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD in .env
                    rm -f /run/secrets/fraud_outbox_monitor_password && sh /monitoring/create-outbox-monitor.sh fraud ; 1 ; set FRAUD_OUTBOX_MONITOR_PASSWORD in .env
                    sh /monitoring/create-outbox-monitor.sh ledger ; 2 ; usage: create-outbox-monitor.sh orchestrator|fraud
                    sh /monitoring/create-outbox-monitor.sh ; 2 ; usage: create-outbox-monitor.sh orchestrator|fraud
                    """)
    void theMonitoringRoleIsNotCreatedFromAnIncompleteCommand(String command, int status, String refusal)
            throws Exception {
        Container.ExecResult result = execute(fraudDatabase, command);

        assertThat(result.getExitCode()).isEqualTo(status);
        assertThat(result.getStderr()).isEqualTo(refusal + "\n");
    }

    /**
     * Over the network, where the database asks for the password; it trusts a connection from its
     * own host.
     */
    private static Container.ExecResult logInAsFraudMonitor(String password) throws IOException, InterruptedException {
        return execute(
                fraudDatabase,
                "PGPASSWORD=%s psql -h postgres-fraud -U fraud_outbox_monitor -d fraud_svc -Atc 'SELECT 1'"
                        .formatted(password));
    }

    /**
     * A copy of a deployment file, shortened so that an alert fires in seconds; the rules test
     * proves the file.
     */
    private static Transferable copyReplacing(Path file, Map<String, String> replacements) throws IOException {
        String content = Files.readString(file);
        for (Map.Entry<String, String> replacement : replacements.entrySet()) {
            assertThat(content).as(file.toString()).contains(replacement.getKey());
            content = content.replace(replacement.getKey(), replacement.getValue());
        }
        return Transferable.of(content);
    }

    private static void start(GenericContainer<?> container) {
        CONTAINERS.add(container);
        container.start();
    }

    private static PostgreSQLContainer startDatabase(String service) throws Exception {
        PostgreSQLContainer database = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
                .withNetwork(network)
                .withNetworkAliases("postgres-" + service)
                .withDatabaseName(service + "_svc");
        database.setCommand(
                strings(composeServiceOf("postgres-" + service).get("command")).toArray(String[]::new));
        start(database);
        database.copyFileToContainer(MountableFile.forHostPath(INFRA.resolve("debezium")), "/debezium");
        database.copyFileToContainer(
                MountableFile.forHostPath(INFRA.resolve("observability/postgres-exporter")), "/monitoring");
        // The connector needs a table to follow; nothing is ever stored in it here.
        run(database, "psql -v ON_ERROR_STOP=1 -c 'CREATE TABLE outbox (id uuid PRIMARY KEY)'");
        database.copyFileToContainer(
                Transferable.of(database.getPassword()), "/run/secrets/" + service + "_db_password");
        database.copyFileToContainer(
                Transferable.of(CONNECTOR_PASSWORD), "/run/secrets/" + service + "_connector_password");
        run(database, "sh /debezium/create-outbox.sh " + service);
        // Twice: a second deployment must succeed.
        for (int deployment = 0; deployment < 2; deployment++) {
            Container.ExecResult result = createMonitoringRole(database, service, MONITOR_PASSWORD);
            assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        }
        return database;
    }

    private static Container.ExecResult createMonitoringRole(
            PostgreSQLContainer database, String service, String password) throws IOException, InterruptedException {
        database.copyFileToContainer(Transferable.of(password), "/run/secrets/" + service + "_outbox_monitor_password");
        return execute(database, "sh /monitoring/create-outbox-monitor.sh " + service);
    }

    private static Container.ExecResult execute(PostgreSQLContainer database, String command)
            throws IOException, InterruptedException {
        return database.execInContainer(
                "sh",
                "-c",
                "export PGUSER=%s PGPASSWORD=%s PGDATABASE=%s; %s"
                        .formatted(
                                database.getUsername(), database.getPassword(), database.getDatabaseName(), command));
    }

    private static void run(PostgreSQLContainer database, String command) throws IOException, InterruptedException {
        Container.ExecResult result = execute(database, command);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    /** Each switch leaves the rest of a 16 MB segment behind, which a slot that is not read retains. */
    private static void writeLogSegments(PostgreSQLContainer database, int segments)
            throws IOException, InterruptedException {
        run(database, "psql -v ON_ERROR_STOP=1 -c 'CREATE TABLE IF NOT EXISTS ballast (id int)'");
        run(
                database,
                ("for segment in $(seq %d); do psql -q -v ON_ERROR_STOP=1 -c 'INSERT INTO ballast VALUES (1)'"
                                + " -c 'SELECT pg_switch_wal()' || exit 1; done")
                        .formatted(segments));
    }

    private static void startExporter(String service) throws IOException {
        Map<String, Object> exporter = composeServiceOf(service);
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse((String) exporter.get("image")))
                .withNetwork(network)
                .withNetworkAliases(service)
                .withCommand(strings(exporter.get("command")).toArray(String[]::new))
                .withExposedPorts(9187)
                .waitingFor(Wait.forHttp("/metrics").forPort(9187));
        environmentOf(exporter).forEach((name, value) -> container.withEnv(name, String.valueOf(value)));
        start(container.withCopyToContainer(Transferable.of(MONITOR_PASSWORD), (String)
                environmentOf(exporter).get("DATA_SOURCE_PASS_FILE")));
        EXPORTERS.put(service, container);
    }

    private static void register(String connector) throws IOException, InterruptedException {
        HttpResponse<String> response = HTTP.send(
                HttpRequest.newBuilder(connectUri("/connectors/" + connector + "/config"))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofFile(
                                INFRA.resolve("debezium/" + connector + "-connector.json")))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    }

    private static void callConnect(String method, String path) throws IOException, InterruptedException {
        HttpResponse<String> response = HTTP.send(
                HttpRequest.newBuilder(connectUri(path))
                        .method(method, HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isIn(202, 204);
    }

    private static URI connectUri(String path) {
        return URI.create("http://" + connect.getHost() + ":" + connect.getMappedPort(8083) + path);
    }

    private static List<JsonNode> query(String expression) {
        URI uri = URI.create("http://" + prometheus.getHost() + ":" + prometheus.getMappedPort(9090)
                + "/api/v1/query?query=" + URLEncoder.encode(expression, StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response =
                    HTTP.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            return JsonMapper.shared()
                    .readTree(response.body())
                    .path("data")
                    .path("result")
                    .valueStream()
                    .toList();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The values a label takes among the firing alerts of one rule. */
    private static List<String> firing(String alert, String label) {
        return query("ALERTS{alertname=\"" + alert + "\",alertstate=\"firing\"}").stream()
                .map(sample -> sample.path("metric").path(label).asString())
                .sorted()
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> composeServiceOf(String name) throws IOException {
        try (Reader reader = Files.newBufferedReader(INFRA.resolve("docker-compose.yml"))) {
            Map<String, Object> compose = new Yaml().load(reader);
            return (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get(name);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> environmentOf(Map<String, Object> service) {
        return (Map<String, Object>) service.get("environment");
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object list) {
        return (List<String>) list;
    }
}
