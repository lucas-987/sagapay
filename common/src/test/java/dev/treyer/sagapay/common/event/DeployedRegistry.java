package dev.treyer.sagapay.common.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * The registry of a deployment: the image of the Compose stack, filled by the step the deployment
 * runs before the services start, from the published schema files.
 */
final class DeployedRegistry implements AutoCloseable {

    private static final String REGISTRY_IMAGE = "quay.io/apicurio/apicurio-registry:3.4.0";
    private static final String SCRIPT_IMAGE = "node:26.15.0-alpine";
    private static final String ALIAS = "apicurio";
    private static final String CONFLUENT_PATH = "/apis/ccompat/v7";
    private static final int PORT = 8080;
    private static final int MANAGEMENT_PORT = 9000;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Network network = Network.newNetwork();
    private final GenericContainer<?> registry = new GenericContainer<>(DockerImageName.parse(REGISTRY_IMAGE))
            .withNetwork(network)
            .withNetworkAliases(ALIAS)
            .withExposedPorts(PORT, MANAGEMENT_PORT)
            .waitingFor(Wait.forHttp("/health/ready").forPort(MANAGEMENT_PORT));

    DeployedRegistry() {
        registry.start();
    }

    /** Where the services read it. */
    URI url() {
        return URI.create("http://" + registry.getHost() + ":" + registry.getMappedPort(PORT) + "/apis/registry/v3");
    }

    void registerPublishedSchemas() {
        try (GenericContainer<?> step = new GenericContainer<>(DockerImageName.parse(SCRIPT_IMAGE))
                .withNetwork(network)
                .withEnv("SCHEMA_REGISTRY_URL", "http://" + ALIAS + ":" + PORT + CONFLUENT_PATH)
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/scripts/registry"), "/scripts/registry")
                .withCopyFileToContainer(MountableFile.forHostPath("../contracts/src/main/resources/avro"), "/schemas")
                .withCommand("node", "/scripts/registry/register-schemas.mjs", "/schemas")
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(2)))) {
            step.start();
        }
    }

    /** A registration through Confluent's API, for a test that needs a schema no deployment publishes. */
    int register(String subject, String schema) {
        return register(subject, Map.of("schema", schema));
    }

    private int register(String subject, Map<String, String> registration) {
        try {
            return send(HttpRequest.newBuilder(confluentUri("/subjects/" + subject + "/versions"))
                            .header("Content-Type", "application/vnd.schemaregistry.v1+json")
                            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(registration))))
                    .get("id")
                    .asInt();
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    int registerJsonSchema(String subject, String schema) {
        return register(subject, Map.of("schemaType", "JSON", "schema", schema));
    }

    /** The identifier Confluent's API gives the latest schema of a subject. */
    int confluentId(String subject) {
        return send(HttpRequest.newBuilder(confluentUri("/subjects/" + subject + "/versions/latest")))
                .get("id")
                .asInt();
    }

    /** The number of schema versions the registry holds, over every subject. */
    int versionCount() {
        return send(HttpRequest.newBuilder(URI.create(url() + "/search/versions?limit=1")))
                .get("count")
                .asInt();
    }

    void stop() {
        registry.stop();
    }

    @Override
    public void close() {
        registry.stop();
        network.close();
    }

    private URI confluentUri(String path) {
        return URI.create("http://" + registry.getHost() + ":" + registry.getMappedPort(PORT) + CONFLUENT_PATH + path);
    }

    private static JsonNode send(HttpRequest.Builder request) {
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException(response.statusCode() + ": " + response.body());
            }
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
