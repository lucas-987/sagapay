package dev.treyer.sagapay.orchestrator;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Applies the deployment's own script and connector configuration once the application has migrated
 * its database, which is when the table they refer to exists.
 */
public final class OutboxDeployment implements ApplicationRunner {

    public static final String CONNECTOR_PASSWORD = "connector-secret";

    private static final String CONNECTOR = "orchestrator-outbox";
    private static final Path DEBEZIUM = Path.of("../infra/debezium");
    private static final Duration PATIENCE = Duration.ofSeconds(90);

    private final PostgreSQLContainer postgres;
    private final GenericContainer<?> connect;
    private final HttpClient http = HttpClient.newHttpClient();

    OutboxDeployment(PostgreSQLContainer postgres, GenericContainer<?> connect) {
        this.postgres = postgres;
        this.connect = connect;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(DEBEZIUM), "/debezium");
        Container.ExecResult result = runScript(CONNECTOR_PASSWORD);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        registerConnector();
    }

    public Container.ExecResult runScript(String connectorPassword) throws IOException, InterruptedException {
        postgres.copyFileToContainer(Transferable.of(postgres.getPassword()), "/run/secrets/orchestrator_db_password");
        postgres.copyFileToContainer(
                Transferable.of(connectorPassword), "/run/secrets/orchestrator_connector_password");
        return postgres.execInContainer(
                "sh",
                "-c",
                "PGUSER=%s PGDATABASE=%s sh /debezium/create-outbox.sh orchestrator"
                        .formatted(postgres.getUsername(), postgres.getDatabaseName()));
    }

    public void registerConnector() throws IOException, InterruptedException {
        callConnector("PUT", "/config", Files.readString(DEBEZIUM.resolve("orchestrator-outbox-connector.json")));
        awaitRunning();
    }

    /** Stops the connector and waits until it runs no task. */
    public void stopConnector() throws IOException, InterruptedException {
        callConnector("PUT", "/stop", "");
        await().atMost(PATIENCE)
                .ignoreExceptions()
                .until(() -> readConnector("/status").path("tasks").isEmpty());
    }

    public void resumeConnector() throws IOException, InterruptedException {
        callConnector("PUT", "/resume", "");
    }

    /**
     * Calls the REST API of the connector at {@code path} below its own, and fails unless the call
     * succeeds.
     */
    public String callConnector(String method, String path, String body) throws IOException, InterruptedException {
        URI uri = URI.create(
                "http://" + connect.getHost() + ":" + connect.getMappedPort(8083) + "/connectors/" + CONNECTOR + path);
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(uri)
                        .header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isBetween(200, 299);
        return response.body();
    }

    public JsonNode readConnector(String path) throws IOException, InterruptedException {
        return JsonMapper.shared().readTree(callConnector("GET", path, ""));
    }

    public void awaitRunning() {
        await().atMost(PATIENCE).ignoreExceptions().untilAsserted(() -> {
            String status = callConnector("GET", "/status", "");
            JsonNode json = JsonMapper.shared().readTree(status);
            assertThat(json.path("connector").path("state").asString())
                    .as(status)
                    .isEqualTo("RUNNING");
            assertThat(json.path("tasks")
                            .valueStream()
                            .map(task -> task.path("state").asString()))
                    .as(status)
                    .containsExactly("RUNNING");
        });
    }
}
