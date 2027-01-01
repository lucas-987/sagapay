package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.fraud.FraudResultTestPayloads;
import dev.treyer.sagapay.fraud.FraudResultsTopic;
import dev.treyer.sagapay.fraud.SchemaRegistryContainer;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.config.OutboxProperties;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.transaction.support.TransactionTemplate;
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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The publication of the fraud outbox as the local stack deploys it: the database settings, the
 * image of Kafka Connect and its worker settings are read from the Compose file, and the
 * deployment's own script and connector configuration are applied.
 */
class FraudOutboxConnectorTest {

    private static final Duration PATIENCE = Duration.ofSeconds(90);
    private static final Path INFRA = Path.of("../infra");
    private static final Path DEBEZIUM = INFRA.resolve("debezium");
    private static final String CONNECTOR = "fraud-outbox";
    private static final String HEARTBEAT_TOPIC = "__debezium-heartbeat.fraud";
    private static final String CONNECTOR_PASSWORD = "connector-secret";
    private static final int METRICS_PORT = 9404;
    private static final Duration REBALANCE_TIMEOUT = Duration.ofSeconds(6);
    private static final String TASK_STATUS = "kafka_connect_connector_task_status";
    private static final String RECORDS_AWAITING_DELIVERY = "kafka_connect_source_record_active_count";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    // Finer than the microsecond the record holds.
    private static final Instant DECIDED_AT = Instant.parse("2026-03-01T10:15:30.123456789Z");
    private static final Instant PUBLISHED_AT = Instant.parse("2026-03-01T10:15:30.123456Z");

    private static final Network NETWORK = Network.newNetwork();

    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"))
            .withNetwork(NETWORK)
            .withListener("kafka:19092")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres-fraud")
            .withDatabaseName("fraud_svc");

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static GenericContainer<?> connect;
    private static AvroEventEncoder encoder;

    @BeforeAll
    static void deploy() throws Exception {
        POSTGRES.setCommand(commandOfTheFraudDatabase().toArray(String[]::new));
        POSTGRES.start();
        KAFKA.start();
        try (Admin admin =
                Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                            new NewTopic(FraudResultsTopic.NAME, 6, (short) 1),
                            new NewTopic(HEARTBEAT_TOPIC, 1, (short) 1)))
                    .all()
                    .get();
        }
        Flyway.configure()
                .dataSource(jdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .placeholders(Map.of("fraudAppUsername", "fraud_app", "fraudAppPassword", "secret"))
                .load()
                .migrate();
        POSTGRES.copyFileToContainer(MountableFile.forHostPath(DEBEZIUM), "/debezium");
        createRolePublicationAndSlot(CONNECTOR_PASSWORD);
        connect = startConnect();
        registerConnector();
        encoder = new AvroEventEncoder(
                new AvroSchemaRegistryClient(SchemaRegistryContainer.url(), Duration.ofSeconds(5)),
                List.of(TransferCleared.class, TransferFlagged.class));
    }

    @AfterAll
    static void stop() {
        if (connect != null) {
            connect.stop();
        }
        KAFKA.stop();
        POSTGRES.stop();
        NETWORK.close();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> composeServiceOf(String name) throws IOException {
        try (Reader reader = Files.newBufferedReader(INFRA.resolve("docker-compose.yml"))) {
            Map<String, Object> compose = new Yaml().load(reader);
            return (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get(name);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> commandOfTheFraudDatabase() throws IOException {
        return (List<String>) composeServiceOf("postgres-fraud").get("command");
    }

    @SuppressWarnings("unchecked")
    private static GenericContainer<?> startConnect() throws IOException {
        Map<String, Object> service = composeServiceOf("kafka-connect");
        // The image Compose builds for this service.
        GenericContainer<?> worker = new GenericContainer<>(new ImageFromDockerfile()
                        .withFileFromPath(".", Path.of("../infra/debezium"))
                        .withBuildArg("DEBEZIUM_IMAGE", (String)
                                ((Map<?, ?>) ((Map<?, ?>) service.get("build")).get("args")).get("DEBEZIUM_IMAGE")))
                .withNetwork(NETWORK)
                .withExposedPorts(8083, METRICS_PORT)
                .withCopyToContainer(Transferable.of(metricsRulesOfTheTest()), "/kafka/config/metrics.yaml")
                .waitingFor(Wait.forHttp("/connectors").forPort(8083));
        ((Map<String, Object>) service.get("environment"))
                .forEach((name, value) -> worker.withEnv(name, String.valueOf(value)));
        worker.withEnv("BOOTSTRAP_SERVERS", "kafka:19092")
                .withCopyToContainer(Transferable.of(CONNECTOR_PASSWORD), "/run/secrets/fraud_connector_password");
        // Shorter than the deployment, which keeps the defaults: an outage of seconds then makes
        // the worker drop its connector, and take it back without waiting minutes.
        worker.withEnv("CONNECT_SESSION_TIMEOUT_MS", "6000")
                .withEnv("CONNECT_HEARTBEAT_INTERVAL_MS", "1000")
                .withEnv("CONNECT_REBALANCE_TIMEOUT_MS", String.valueOf(REBALANCE_TIMEOUT.toMillis()))
                .withEnv("SHUTDOWN_TIMEOUT", "1000")
                .withEnv("CONNECT_SCHEDULED_REBALANCE_MAX_DELAY_MS", "1000");
        // Shorter too: the offsets, which show that a snapshot is over, are read once the worker
        // has saved them. The image overwrites the worker settings for this and for the stop of a
        // task with variables of its own.
        worker.withEnv("OFFSET_FLUSH_INTERVAL_MS", "1000");
        worker.start();
        return worker;
    }

    /**
     * The rules of the stack, plus the one metric that tells a test the connector is waiting on the
     * broker.
     */
    @SuppressWarnings("unchecked")
    private static String metricsRulesOfTheTest() throws IOException {
        try (Reader reader = Files.newBufferedReader(DEBEZIUM.resolve("metrics.yaml"))) {
            Map<String, Object> rules = new Yaml().load(reader);
            ((List<String>) rules.get("includeObjectNames")).add("kafka.connect:type=source-task-metrics,*");
            // The value is named in the pattern, so that the average and the maximum of the
            // attribute do not match.
            ((List<Map<String, Object>>) rules.get("rules"))
                    .add(Map.of(
                            "pattern",
                            "kafka.connect<type=source-task-metrics, connector=(.+), task=(.+)><>source-record-active-count: (.+)",
                            "name",
                            RECORDS_AWAITING_DELIVERY,
                            "value",
                            "$3",
                            "labels",
                            Map.of("connector", "$1")));
            return new Yaml().dump(rules);
        }
    }

    private static List<String> seriesOfMetric(String metric) throws IOException, InterruptedException {
        URI metrics =
                URI.create("http://" + connect.getHost() + ":" + connect.getMappedPort(METRICS_PORT) + "/metrics");
        return HTTP.send(HttpRequest.newBuilder(metrics).build(), HttpResponse.BodyHandlers.ofString())
                .body()
                .lines()
                .filter(line -> line.startsWith(metric + "{"))
                .toList();
    }

    /** The records the connector has read from its database and Kafka has not acknowledged. */
    private static double countRecordsAwaitingDelivery() throws IOException, InterruptedException {
        return seriesOfMetric(RECORDS_AWAITING_DELIVERY).stream()
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .sum();
    }

    private static org.testcontainers.containers.Container.ExecResult runDeploymentScript(String connectorPassword)
            throws Exception {
        POSTGRES.copyFileToContainer(Transferable.of(POSTGRES.getPassword()), "/run/secrets/fraud_db_password");
        POSTGRES.copyFileToContainer(Transferable.of(connectorPassword), "/run/secrets/fraud_connector_password");
        return POSTGRES.execInContainer(
                "sh",
                "-c",
                "PGUSER=%s PGDATABASE=%s sh /debezium/create-outbox.sh fraud"
                        .formatted(POSTGRES.getUsername(), POSTGRES.getDatabaseName()));
    }

    private static void createRolePublicationAndSlot(String connectorPassword) throws Exception {
        org.testcontainers.containers.Container.ExecResult result = runDeploymentScript(connectorPassword);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    private static HttpResponse<String> callConnect(String method, String path, HttpRequest.BodyPublisher body)
            throws Exception {
        URI uri = URI.create("http://" + connect.getHost() + ":" + connect.getMappedPort(8083) + path);
        return HTTP.send(
                HttpRequest.newBuilder(uri)
                        .header("Content-Type", "application/json")
                        .method(method, body)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void registerConnector() throws Exception {
        HttpResponse<String> response = callConnect(
                "PUT",
                "/connectors/" + CONNECTOR + "/config",
                HttpRequest.BodyPublishers.ofFile(DEBEZIUM.resolve("fraud-outbox-connector.json")));
        assertThat(response.statusCode()).as(response.body()).isIn(200, 201);
        awaitStates("RUNNING", "RUNNING");
    }

    private static void awaitStates(String connectorState, String... taskStates) {
        await().atMost(PATIENCE).ignoreExceptions().untilAsserted(() -> {
            String status = callConnect(
                            "GET", "/connectors/" + CONNECTOR + "/status", HttpRequest.BodyPublishers.noBody())
                    .body();
            var json = JsonMapper.shared().readTree(status);
            assertThat(json.path("connector").path("state").asString())
                    .as(status)
                    .isEqualTo(connectorState);
            assertThat(json.path("tasks")
                            .valueStream()
                            .map(task -> task.path("state").asString()))
                    .as(status)
                    .containsExactly(taskStates);
        });
    }

    /**
     * The connector's configuration with the settings of a republication over it, as the procedure
     * merges them.
     */
    private static String republicationConfiguration() throws IOException {
        ObjectNode configuration = (ObjectNode)
                JsonMapper.shared().readTree(Files.readString(DEBEZIUM.resolve("fraud-outbox-connector.json")));
        configuration.setAll((ObjectNode)
                JsonMapper.shared().readTree(Files.readString(DEBEZIUM.resolve("outbox-republication.json"))));
        return configuration.toString();
    }

    private static boolean hasLeftTheSnapshot() throws Exception {
        String body = callConnect("GET", "/connectors/" + CONNECTOR + "/offsets", HttpRequest.BodyPublishers.noBody())
                .body();
        var offsets = JsonMapper.shared().readTree(body).path("offsets");
        return !offsets.isEmpty() && !offsets.get(0).path("offset").has("snapshot");
    }

    // Read from the container at each call: a restart gives it another host port.
    private static String jdbcUrl() {
        String port =
                POSTGRES.getCurrentContainerInfo().getNetworkSettings().getPorts().getBindings().entrySet().stream()
                        .filter(binding -> binding.getKey().getPort() == 5432)
                        .findFirst()
                        .orElseThrow()
                        .getValue()[0]
                        .getHostPortSpec();
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + port + "/" + POSTGRES.getDatabaseName();
    }

    private static DriverManagerDataSource dataSourceOf(String user, String password) {
        return new DriverManagerDataSource(jdbcUrl(), user, password);
    }

    private static JdbcTemplate owner() {
        return new JdbcTemplate(dataSourceOf(POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    /**
     * Writes the results in one transaction each, as the fraud service does, in the trace of {@code
     * traceparent}.
     */
    private static void store(String traceparent, OutgoingFraudResultEvent... results) {
        DriverManagerDataSource dataSource = dataSourceOf("fraud_app", "secret");
        FraudResultPostgresAdapter adapter = new FraudResultPostgresAdapter(
                JdbcClient.create(dataSource), encoder, tracerIn(traceparent), new OutboxProperties(65536));
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        for (OutgoingFraudResultEvent result : results) {
            transaction.executeWithoutResult(status -> adapter.enqueue(result));
        }
    }

    private static Tracer tracerIn(String traceparent) {
        Tracer tracer = mock(Tracer.class);
        if (traceparent == null) {
            return tracer;
        }
        Span span = mock(Span.class);
        TraceContext context = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn(traceparent.substring(3, 35));
        when(context.spanId()).thenReturn(traceparent.substring(36, 52));
        when(context.sampled()).thenReturn(true);
        return tracer;
    }

    private static OutgoingFraudResultEvent cleared(UUID transfer, UUID sender, String modelVersion) {
        return new OutgoingFraudResultEvent.TransferCleared(
                transfer, sender, new BigDecimal("0.35"), List.of(FraudRule.NEW_RECIPIENT), modelVersion, DECIDED_AT);
    }

    private static OutgoingFraudResultEvent flagged(UUID transfer, UUID sender) {
        return new OutgoingFraudResultEvent.TransferFlagged(
                transfer,
                sender,
                new BigDecimal("0.70"),
                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                "rules-v1",
                DECIDED_AT);
    }

    private static ConsumerFactory<String, byte[]> consumers() {
        return new DefaultKafkaConsumerFactory<>(
                Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()));
    }

    private static List<ConsumerRecord<String, byte[]>> awaitRecords(UUID transfer, int count) {
        List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
        await().atMost(PATIENCE).untilAsserted(() -> {
            records.clear();
            records.addAll(FraudResultsTopic.recordsKeyedBy(consumers(), transfer.toString()));
            assertThat(records).hasSize(count);
        });
        return records;
    }

    private static List<String> modelVersionsOf(List<ConsumerRecord<String, byte[]>> records) {
        return records.stream()
                .map(record -> ((TransferCleared) FraudResultTestPayloads.decode(record.value())).getModelVersion())
                .toList();
    }

    private static Map<String, String> headersOf(ConsumerRecord<String, byte[]> record) {
        Map<String, String> headers = new HashMap<>();
        for (Header header : record.headers()) {
            String value = header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8);
            assertThat(headers.containsKey(header.key()))
                    .as("one %s header", header.key())
                    .isFalse();
            headers.put(header.key(), value);
        }
        return headers;
    }

    private static Map<String, Object> rowOf(UUID transfer) {
        return owner().queryForMap("select id, payload, created_at from outbox where aggregate_id = ?", transfer);
    }

    /** The headers of the publication of {@code row}; {@code ce_time} is compared as an instant. */
    private static void assertPublishedAsStored(
            ConsumerRecord<String, byte[]> record, UUID transfer, String type, String traceparent) {
        Map<String, Object> row = rowOf(transfer);
        Map<String, String> headers = headersOf(record);

        assertThat(record.key()).isEqualTo(transfer.toString());
        assertThat(record.value()).isEqualTo((byte[]) row.get("payload"));
        assertThat(Instant.parse(headers.remove("ce_time")))
                .isEqualTo(((java.sql.Timestamp) row.get("created_at")).toInstant());
        Map<String, String> expected = new HashMap<>();
        expected.put("ce_specversion", "1.0");
        expected.put("ce_id", row.get("id").toString());
        expected.put("ce_source", "fraud-detection-service");
        expected.put("ce_type", type);
        expected.put("ce_subject", transfer.toString());
        expected.put("traceparent", traceparent);
        assertThat(headers).isEqualTo(expected);
    }

    @Test
    void aClearedResultIsPublishedWithTheBytesOfItsRowTheTransferAsKeyAndItsAttributesInHeaders() {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();

        store(TRACEPARENT, cleared(transfer, sender, "rules-v1"));

        ConsumerRecord<String, byte[]> record = awaitRecords(transfer, 1).getFirst();
        assertPublishedAsStored(record, transfer, "TransferCleared.v1", TRACEPARENT);
        assertThat(FraudResultTestPayloads.decode(record.value()))
                .isEqualTo(new TransferCleared(
                        transfer, sender, 0.35, List.of(ScreeningRule.NEW_RECIPIENT), "rules-v1", PUBLISHED_AT));
    }

    @Test
    void aFlaggedResultIsPublishedUnderItsOwnType() {
        UUID transfer = UUID.randomUUID();

        store(TRACEPARENT, flagged(transfer, UUID.randomUUID()));

        assertPublishedAsStored(awaitRecords(transfer, 1).getFirst(), transfer, "TransferFlagged.v1", TRACEPARENT);
    }

    @Test
    void aRowStoredOutsideAnyTraceIsPublishedWithATraceparentWithoutValue() {
        UUID transfer = UUID.randomUUID();

        store(null, cleared(transfer, UUID.randomUUID(), "rules-v1"));

        assertPublishedAsStored(awaitRecords(transfer, 1).getFirst(), transfer, "TransferCleared.v1", null);
    }

    @Test
    void theResultsOfATransferArriveInTheOrderInWhichTheyWereStored() {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        List<String> versions =
                IntStream.range(0, 20).mapToObj(index -> "rules-" + index).toList();

        store(
                TRACEPARENT,
                versions.stream()
                        .map(version -> cleared(transfer, sender, version))
                        .toArray(OutgoingFraudResultEvent[]::new));

        assertThat(modelVersionsOf(awaitRecords(transfer, versions.size()))).isEqualTo(versions);
    }

    @Test
    void aResultOfARolledBackTransactionIsNotPublished() {
        UUID rolledBack = UUID.randomUUID();
        UUID committed = UUID.randomUUID();
        DriverManagerDataSource dataSource = dataSourceOf("fraud_app", "secret");
        FraudResultPostgresAdapter adapter = new FraudResultPostgresAdapter(
                JdbcClient.create(dataSource), encoder, tracerIn(null), new OutboxProperties(65536));

        new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status -> {
            adapter.enqueue(cleared(rolledBack, UUID.randomUUID(), "rules-v1"));
            status.setRollbackOnly();
        });
        // Published after the rolled back one in the log: once it arrives, the other would have too.
        store(null, cleared(committed, UUID.randomUUID(), "rules-v1"));

        awaitRecords(committed, 1);
        assertThat(FraudResultsTopic.recordsKeyedBy(consumers(), rolledBack.toString()))
                .isEmpty();
    }

    @Test
    void theDeletionOfAPublishedRowPublishesNothing() {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        store(TRACEPARENT, cleared(transfer, sender, "deleted"));
        awaitRecords(transfer, 1);
        owner().update("update outbox set created_at = now() - interval '4 days' where aggregate_id = ?", transfer);

        new FraudResultPostgresAdapter(
                        JdbcClient.create(dataSourceOf("fraud_app", "secret")),
                        mock(AvroEventEncoder.class),
                        mock(Tracer.class),
                        mock(OutboxProperties.class))
                .purgeFraudResults(Instant.now().minus(Duration.ofDays(3)), 100);

        assertThat(owner().queryForList("select id from outbox where aggregate_id = ?", UUID.class, transfer))
                .isEmpty();
        // Stored after the deletion in the log: once it arrives, a record of the deletion would have too.
        store(TRACEPARENT, cleared(transfer, sender, "following"));
        assertThat(modelVersionsOf(awaitRecords(transfer, 2))).containsExactly("deleted", "following");
    }

    @Test
    void resultsStoredWhileTheConnectorIsStoppedArePublishedInOrderWhenItRestarts() throws Exception {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        callConnect("PUT", "/connectors/" + CONNECTOR + "/stop", HttpRequest.BodyPublishers.noBody());
        awaitStates("STOPPED");

        store(TRACEPARENT, cleared(transfer, sender, "first"), cleared(transfer, sender, "second"));
        callConnect("PUT", "/connectors/" + CONNECTOR + "/resume", HttpRequest.BodyPublishers.noBody());

        assertThat(modelVersionsOf(awaitRecords(transfer, 2))).containsExactly("first", "second");
        awaitStates("RUNNING", "RUNNING");
    }

    @Test
    void theConnectorPublishesWhatWasStoredAroundARestartOfTheDatabase() {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        store(TRACEPARENT, cleared(transfer, sender, "before"));

        POSTGRES.getDockerClient()
                .restartContainerCmd(POSTGRES.getContainerId())
                .exec();
        await().atMost(PATIENCE)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(owner().queryForObject("select 1", Integer.class))
                        .isEqualTo(1));
        store(TRACEPARENT, cleared(transfer, sender, "after"));

        // At least once: a restart may publish a result again.
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(
                                modelVersionsOf(FraudResultsTopic.recordsKeyedBy(consumers(), transfer.toString()))
                                        .stream()
                                        .distinct())
                        .containsExactly("before", "after"));
        awaitStates("RUNNING", "RUNNING");
    }

    @Test
    @Tag("M3-S19")
    @DisplayName("A fraud result republished after a crash keeps its identity")
    void aResultPublishedAgainFromANewSlotKeepsItsIdentity() throws Exception {
        UUID transfer = UUID.randomUUID();
        store(TRACEPARENT, cleared(transfer, UUID.randomUUID(), "rules-v1"));
        awaitRecords(transfer, 1);
        String storedEventId = rowOf(transfer).get("id").toString();

        callConnect("PUT", "/connectors/" + CONNECTOR + "/stop", HttpRequest.BodyPublishers.noBody());
        awaitStates("STOPPED");
        callConnect("DELETE", "/connectors/" + CONNECTOR + "/offsets", HttpRequest.BodyPublishers.noBody());
        owner().execute("select pg_drop_replication_slot('fraud_outbox')");
        createRolePublicationAndSlot(CONNECTOR_PASSWORD);
        // A snapshot reads the table, which the role of the connector may not do: the procedure
        // lets it for this run.
        owner().execute("grant select on outbox to fraud_connector");
        callConnect(
                "PUT",
                "/connectors/" + CONNECTOR + "/config",
                HttpRequest.BodyPublishers.ofString(republicationConfiguration()));
        callConnect("PUT", "/connectors/" + CONNECTOR + "/resume", HttpRequest.BodyPublishers.noBody());

        assertThat(awaitRecords(transfer, 2))
                .extracting(record -> headersOf(record).get("ce_id"))
                .containsExactly(storedEventId, storedEventId);
        // A change of configuration restarts the task, which would interrupt an unfinished snapshot.
        await().atMost(PATIENCE).ignoreExceptions().until(FraudOutboxConnectorTest::hasLeftTheSnapshot);
        owner().execute("revoke select on outbox from fraud_connector");
        registerConnector();
    }

    @Test
    @DisplayName("The connector sends heartbeats, which its converters can write")
    void theConnectorSendsHeartbeatsWhileNothingIsStored() {
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(
                Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
                new StringDeserializer(),
                new ByteArrayDeserializer())) {
            TopicPartition heartbeats = new TopicPartition(HEARTBEAT_TOPIC, 0);
            consumer.assign(List.of(heartbeats));
            consumer.seekToEnd(List.of(heartbeats));
            long start = consumer.position(heartbeats);

            await().atMost(PATIENCE).untilAsserted(() -> {
                consumer.poll(Duration.ofMillis(200));
                assertThat(consumer.position(heartbeats)).isGreaterThan(start);
            });
        }
        awaitStates("RUNNING", "RUNNING");
    }

    @Test
    void resultsStoredWhileKafkaIsUnavailableArePublishedInOrderOnceItIsBack() throws Exception {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        // Paused rather than stopped, so that the broker keeps the address the connector knows.
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            store(TRACEPARENT, cleared(transfer, sender, "first"), cleared(transfer, sender, "second"));
            // Not before: the connector has to meet the outage, with the results in hand.
            await().atMost(PATIENCE).until(() -> countRecordsAwaitingDelivery() >= 2);
            awaitStates("RUNNING", "RUNNING");
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        // At least once: a send that timed out may still have reached the broker.
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(
                                modelVersionsOf(FraudResultsTopic.recordsKeyedBy(consumers(), transfer.toString()))
                                        .stream()
                                        .distinct())
                        .containsExactly("first", "second"));
        awaitStates("RUNNING", "RUNNING");
    }

    @Test
    void aConnectorDroppedByItsWorkerDuringAnOutagePublishesEveryResultInOrder() throws Exception {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        awaitStates("RUNNING", "RUNNING");
        assertThat(seriesOfMetric(TASK_STATUS)).hasSize(1);
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            store(TRACEPARENT, cleared(transfer, sender, "first"), cleared(transfer, sender, "second"));
            await().atMost(PATIENCE).until(() -> seriesOfMetric(TASK_STATUS).isEmpty());
            store(TRACEPARENT, cleared(transfer, sender, "third"));
            // An outage that outlasts the rebalance timeout of the worker. Nothing the worker shows tells that
            // it has, so the test waits that long.
            await().pollDelay(REBALANCE_TIMEOUT.plusSeconds(2)).until(() -> true);
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        // At least once: results sent without their position being saved are sent again.
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(
                                modelVersionsOf(FraudResultsTopic.recordsKeyedBy(consumers(), transfer.toString()))
                                        .stream()
                                        .distinct())
                        .containsExactly("first", "second", "third"));
        awaitStates("RUNNING", "RUNNING");
    }

    @Test
    void anErrorThatCannotBeRetriedStopsTheTaskAndNothingIsSkippedOnceItIsRepaired() throws Exception {
        UUID transfer = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        // A topic that accepts no record of this size: the broker refuses each one for good.
        limitRecordSize(new AlterConfigOp(
                new ConfigEntry(TopicConfig.MAX_MESSAGE_BYTES_CONFIG, "100"), AlterConfigOp.OpType.SET));
        try {
            store(TRACEPARENT, cleared(transfer, sender, "refused"));
            awaitStates("RUNNING", "FAILED");
            store(TRACEPARENT, cleared(transfer, sender, "following"));
        } finally {
            limitRecordSize(new AlterConfigOp(
                    new ConfigEntry(TopicConfig.MAX_MESSAGE_BYTES_CONFIG, ""), AlterConfigOp.OpType.DELETE));
        }

        callConnect(
                "POST",
                "/connectors/" + CONNECTOR + "/restart?includeTasks=true&onlyFailed=true",
                HttpRequest.BodyPublishers.noBody());

        assertThat(modelVersionsOf(awaitRecords(transfer, 2))).containsExactly("refused", "following");
        awaitStates("RUNNING", "RUNNING");
    }

    private static void limitRecordSize(AlterConfigOp change) throws Exception {
        try (Admin admin =
                Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            ConfigResource topic = new ConfigResource(ConfigResource.Type.TOPIC, FraudResultsTopic.NAME);
            admin.incrementalAlterConfigs(Map.of(topic, List.of(change))).all().get();
        }
    }

    @Test
    void aSecondDeploymentKeepsWhatTheSlotHasNotPublished() throws Exception {
        UUID transfer = UUID.randomUUID();
        callConnect("PUT", "/connectors/" + CONNECTOR + "/stop", HttpRequest.BodyPublishers.noBody());
        awaitStates("STOPPED");
        store(TRACEPARENT, cleared(transfer, UUID.randomUUID(), "waiting"));

        createRolePublicationAndSlot(CONNECTOR_PASSWORD);
        callConnect("PUT", "/connectors/" + CONNECTOR + "/resume", HttpRequest.BodyPublishers.noBody());
        registerConnector();

        assertThat(modelVersionsOf(awaitRecords(transfer, 1))).containsExactly("waiting");
        assertThat(owner().queryForList("select slot_name from pg_replication_slots", String.class))
                .containsExactly("fraud_outbox");
    }

    @Test
    void aSecondDeploymentGivesTheRoleOfTheConnectorItsNewPassword() throws Exception {
        String rotated = "rotated-secret";
        try {
            createRolePublicationAndSlot(rotated);

            assertThat(new JdbcTemplate(dataSourceOf("fraud_connector", rotated))
                            .queryForObject("select 1", Integer.class))
                    .isEqualTo(1);
            assertThatThrownBy(() -> new JdbcTemplate(dataSourceOf("fraud_connector", CONNECTOR_PASSWORD))
                            .queryForObject("select 1", Integer.class))
                    .rootCause()
                    .hasMessage("FATAL: password authentication failed for user \"fraud_connector\"");
        } finally {
            createRolePublicationAndSlot(CONNECTOR_PASSWORD);
        }
    }

    @Test
    void theDeploymentRefusesAnEmptyConnectorPassword() throws Exception {
        org.testcontainers.containers.Container.ExecResult result = runDeploymentScript("");

        assertThat(result.getExitCode()).isEqualTo(1);
        assertThat(result.getStderr()).isEqualTo("set FRAUD_CONNECTOR_PASSWORD in .env\n");
        assertThat(result.getStdout()).isEmpty();
    }

    @Test
    void theDeploymentRefusesAMissingConnectorPasswordFile() throws Exception {
        POSTGRES.execInContainer("rm", "-f", "/run/secrets/fraud_connector_password");

        org.testcontainers.containers.Container.ExecResult result =
                POSTGRES.execInContainer("sh", "-c", "sh /debezium/create-outbox.sh fraud");

        assertThat(result.getExitCode()).isEqualTo(1);
        assertThat(result.getStderr()).isEqualTo("set FRAUD_CONNECTOR_PASSWORD in .env\n");
        assertThat(result.getStdout()).isEmpty();
    }

    @ParameterizedTest(name = "the deployment refuses [{0}] and says how to call it")
    @ValueSource(strings = {"", "ledger"})
    void theDeploymentRefusesAnArgumentThatNamesNoService(String argument) throws Exception {
        org.testcontainers.containers.Container.ExecResult result =
                POSTGRES.execInContainer("sh", "-c", "sh /debezium/create-outbox.sh " + argument);

        assertThat(result.getExitCode()).isEqualTo(2);
        assertThat(result.getStderr()).isEqualTo("usage: create-outbox.sh orchestrator|fraud\n");
        assertThat(result.getStdout()).isEmpty();
    }

    @ParameterizedTest(name = "{0} is refused to the role of the connector")
    @CsvSource(delimiter = '|', textBlock = """
                    select * from fraud_cases                                       | fraud_cases
                    select * from processed_events                                  | processed_events
                    select * from outbox                                            | outbox
                    insert into fraud_cases (transfer_id) values (gen_random_uuid()) | fraud_cases
                    update fraud_cases set status = 'OPEN'                          | fraud_cases
                    delete from fraud_cases                                         | fraud_cases
                    insert into processed_events (event_id, consumer) values (gen_random_uuid(), 'c') | processed_events
                    update processed_events set consumer = 'c'                      | processed_events
                    delete from processed_events                                    | processed_events
                    insert into outbox (aggregate_type) values ('a')                | outbox
                    update outbox set aggregate_type = 'a'                          | outbox
                    delete from outbox                                              | outbox
                    truncate fraud_cases                                            | fraud_cases
                    """)
    void theRoleOfTheConnectorCanNeitherReadNorWriteATable(String statement, String table) {
        JdbcTemplate connector = new JdbcTemplate(dataSourceOf("fraud_connector", CONNECTOR_PASSWORD));

        assertThatThrownBy(() -> connector.execute(statement))
                .rootCause()
                .hasMessage("ERROR: permission denied for table " + table);
    }
}
