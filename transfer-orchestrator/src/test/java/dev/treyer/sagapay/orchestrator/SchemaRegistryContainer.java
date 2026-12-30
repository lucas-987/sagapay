package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificData;
import org.apache.avro.specific.SpecificRecord;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * A schema registry holding the schemas of the events this service reads and writes, registered as
 * the deployment registers them. One serves the whole test run, since its content never changes: a
 * test that stops the registry starts its own.
 */
public final class SchemaRegistryContainer {

    private static final int PORT = 8080;
    private static final int MANAGEMENT_PORT = 9000;
    private static final List<Class<? extends SpecificRecord>> RECORDS = List.of(
            FundsReserved.class,
            TransferBlocked.class,
            TransferFailed.class,
            TransferInitiated.class,
            TransferPosted.class,
            TransferCleared.class,
            TransferFlagged.class);

    private static final URI SHARED = urlOf(start());

    private SchemaRegistryContainer() {}

    public static URI url() {
        return SHARED;
    }

    public static GenericContainer<?> start() {
        GenericContainer<?> registry = new GenericContainer<>(
                        DockerImageName.parse("quay.io/apicurio/apicurio-registry:3.4.0"))
                .withExposedPorts(PORT, MANAGEMENT_PORT)
                .waitingFor(Wait.forHttp("/health/ready").forPort(MANAGEMENT_PORT));
        registry.start();
        RECORDS.forEach(record -> register(confluentUrlOf(registry), record));
        return registry;
    }

    public static URI urlOf(GenericContainer<?> registry) {
        return URI.create("http://" + registry.getHost() + ":" + registry.getMappedPort(PORT) + "/apis/registry/v3");
    }

    /** Confluent's API, through which the deployment registers. */
    private static URI confluentUrlOf(GenericContainer<?> registry) {
        return urlOf(registry).resolve("/apis/ccompat/v7");
    }

    private static void register(URI registry, Class<? extends SpecificRecord> record) {
        String subject = SpecificData.get().getSchema(record).getFullName();
        try (InputStream file = record.getResourceAsStream("/avro/" + record.getSimpleName() + ".avsc")) {
            String body = JsonMapper.builder()
                    .build()
                    .writeValueAsString(Map.of("schema", new String(file.readAllBytes(), StandardCharsets.UTF_8)));
            HttpResponse<String> response = HttpClient.newHttpClient()
                    .send(
                            HttpRequest.newBuilder(URI.create(registry + "/subjects/" + subject + "/versions"))
                                    .header("Content-Type", "application/vnd.schemaregistry.v1+json")
                                    .POST(HttpRequest.BodyPublishers.ofString(body))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException(subject + " is not registered: " + response.body());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
