package dev.treyer.sagapay.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The registry and the deployment step that fills it, with the images, the settings and the script
 * the Compose file gives them, against a new registry for each test.
 */
@Testcontainers
class SchemaRegistrationTest {

    private static final List<String> SUBJECTS = List.of(
            "dev.treyer.sagapay.fraud.v1.TransferCleared",
            "dev.treyer.sagapay.fraud.v1.TransferFlagged",
            "dev.treyer.sagapay.transfer.v1.FundsReserved",
            "dev.treyer.sagapay.transfer.v1.TransferBlocked",
            "dev.treyer.sagapay.transfer.v1.TransferFailed",
            "dev.treyer.sagapay.transfer.v1.TransferInitiated",
            "dev.treyer.sagapay.transfer.v1.TransferPosted");
    private static final String CHANGED_SUBJECT = "dev.treyer.sagapay.transfer.v1.TransferInitiated";
    private static final String REGISTRY_API = "/apis/ccompat/v7";

    private static final Path REPOSITORY =
            Path.of(System.getProperty("user.dir")).getParent();
    private static final Path SCHEMAS = REPOSITORY.resolve("contracts/src/main/resources/avro");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Network NETWORK = Network.newNetwork();

    @Container
    private final PostgreSQLContainer database = new PostgreSQLContainer(DockerImageName.parse(
                            (String) composeService("postgres-apicurio").get("image"))
                    .asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("apicurio_svc")
            .withPassword("registry-database-password")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres-apicurio");

    @Container
    private final GenericContainer<?> registry = new GenericContainer<>(
                    DockerImageName.parse((String) composeService("apicurio").get("image")))
            .dependsOn(database)
            .withNetwork(NETWORK)
            .withNetworkAliases("apicurio")
            .withEnv(registryEnvironment())
            .withCopyToContainer(Transferable.of(database.getPassword()), registryPasswordFile())
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000));

    @Container
    private final GenericContainer<?> registration = new GenericContainer<>(DockerImageName.parse(
                    (String) composeService("apicurio-schema-init").get("image")))
            .withNetwork(NETWORK)
            .withEnv(environmentOf("apicurio-schema-init"))
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPOSITORY.resolve("infra/scripts/registry")), "/scripts/registry")
            .withCopyFileToContainer(MountableFile.forHostPath(SCHEMAS), "/schemas")
            .withCreateContainerCmdModifier(command -> command.withEntrypoint("tail", "-f", "/dev/null"));

    @Test
    void registersEachOfTheSevenSchemasUnderTheFullRule() throws Exception {
        register();

        assertThat(get("/subjects")).isEqualTo(JSON.valueToTree(SUBJECTS));
        for (String subject : SUBJECTS) {
            String name = subject.substring(subject.lastIndexOf('.') + 1);
            assertThat(get("/config/" + subject)).isEqualTo(JSON.readTree("{\"compatibilityLevel\":\"FULL\"}"));
            assertThat(get("/subjects/" + subject + "/versions")).isEqualTo(JSON.readTree("[1]"));
            assertThat(JSON.readTree(get("/subjects/" + subject + "/versions/1")
                            .get("schema")
                            .asText()))
                    .isEqualTo(JSON.readTree(SCHEMAS.resolve(name + ".avsc").toFile()));
        }
    }

    @Test
    void aSecondRunRegistersNothingNew() throws Exception {
        String first = register();

        String second = register();

        assertThat(second).isEqualTo(first);
        assertThat(get("/subjects")).isEqualTo(JSON.valueToTree(SUBJECTS));
        for (String subject : SUBJECTS) {
            assertThat(get("/subjects/" + subject + "/versions")).isEqualTo(JSON.readTree("[1]"));
        }
    }

    @Test
    void acceptsACompatibleChange() throws Exception {
        register();

        HttpResponse<String> answer = registerSchema(schemaWith("""
                {"name": "note", "type": ["null", "string"], "default": null}"""));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(get("/subjects/" + CHANGED_SUBJECT + "/versions")).isEqualTo(JSON.readTree("[1,2]"));
    }

    @Test
    void rejectsANewFieldWithoutADefaultValue() throws Exception {
        register();

        HttpResponse<String> answer = registerSchema(schemaWith("""
                {"name": "note", "type": "string"}"""));

        assertThat(answer.statusCode()).isEqualTo(409);
        assertThat(get("/subjects/" + CHANGED_SUBJECT + "/versions")).isEqualTo(JSON.readTree("[1]"));
    }

    // The default symbol of the enum is what a consumer on the old schema reads in place of the new one.
    @Test
    void acceptsASymbolAddedToAnEnumThatHasADefault() throws Exception {
        register();
        ObjectNode schema = (ObjectNode)
                JSON.readTree(SCHEMAS.resolve("TransferFailed.avsc").toFile());
        ((ArrayNode) schema.at("/fields/5/type/1/symbols")).add("ACCOUNT_CLOSED");

        HttpResponse<String> answer = registerSchema("dev.treyer.sagapay.transfer.v1.TransferFailed", schema);

        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        assertThat(get("/subjects/dev.treyer.sagapay.transfer.v1.TransferFailed/versions"))
                .isEqualTo(JSON.readTree("[1,2]"));
    }

    // A consumer on the old schema cannot read an event that lacks a field with no default.
    @Test
    void rejectsTheRemovalOfAFieldWithoutADefaultValue() throws Exception {
        register();

        HttpResponse<String> answer = registerSchema(schemaWithout("recipientId"));

        assertThat(answer.statusCode()).isEqualTo(409);
        assertThat(get("/subjects/" + CHANGED_SUBJECT + "/versions")).isEqualTo(JSON.readTree("[1]"));
    }

    @Test
    void theCheckOfAPullRequestPassesOnACompatibleChange() throws Exception {
        ExecResult result = checkCompatibilityOf(schemaWith("""
                {"name": "note", "type": ["null", "string"], "default": null}"""));

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(result.getStdout()).isEqualTo("the schemas are compatible with the base\n");
    }

    @Test
    void theCheckOfAPullRequestFailsOnANewFieldWithoutADefaultValue() throws Exception {
        ExecResult result = checkCompatibilityOf(schemaWith("""
                {"name": "note", "type": "string"}"""));

        assertThat(result.getExitCode()).isEqualTo(1);
        // The reason is the registry's own wording, which names the field.
        assertThat(result.getStderr()).isEqualTo(CHANGED_SUBJECT + " is incompatible: note at /fields/5\n");
    }

    @Test
    void theCheckOfAPullRequestFailsOnTheRemovalOfAFieldWithoutADefaultValue() throws Exception {
        ExecResult result = checkCompatibilityOf(schemaWithout("recipientId"));

        assertThat(result.getExitCode()).isEqualTo(1);
        assertThat(result.getStderr()).isEqualTo(CHANGED_SUBJECT + " is incompatible: recipientId at /fields/2\n");
    }

    // A new event has no earlier version to stay compatible with.
    @Test
    void theCheckOfAPullRequestPassesOnARecordTheBaseDoesNotHold() throws Exception {
        ExecResult result =
                checkCompatibilityOf("TransferReversed.avsc", publishedSchema().put("name", "TransferReversed"));

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(result.getStdout()).isEqualTo("the schemas are compatible with the base\n");
    }

    private ExecResult checkCompatibilityOf(ObjectNode schema) throws IOException, InterruptedException {
        return checkCompatibilityOf("TransferInitiated.avsc", schema);
    }

    private ExecResult checkCompatibilityOf(String file, ObjectNode schema) throws IOException, InterruptedException {
        registration.execInContainer("cp", "-r", "/schemas", "/candidate");
        registration.copyFileToContainer(Transferable.of(JSON.writeValueAsString(schema)), "/candidate/" + file);
        return registration.execInContainer(
                "node", "/scripts/registry/check-compatibility.mjs", "/schemas", "/candidate");
    }

    private ObjectNode schemaWith(String newField) throws IOException {
        ObjectNode schema = publishedSchema();
        schema.withArray("fields").add(JSON.readTree(newField));
        return schema;
    }

    private ObjectNode schemaWithout(String field) throws IOException {
        ObjectNode schema = publishedSchema();
        for (Iterator<JsonNode> fields = schema.withArray("fields").elements(); fields.hasNext(); ) {
            if (fields.next().get("name").asText().equals(field)) {
                fields.remove();
            }
        }
        return schema;
    }

    private ObjectNode publishedSchema() throws IOException {
        return (ObjectNode)
                JSON.readTree(SCHEMAS.resolve("TransferInitiated.avsc").toFile());
    }

    private String register() throws IOException, InterruptedException {
        ExecResult result = registration.execInContainer("node", "/scripts/registry/register-schemas.mjs", "/schemas");
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout();
    }

    private HttpResponse<String> registerSchema(ObjectNode schema) throws IOException, InterruptedException {
        return registerSchema(CHANGED_SUBJECT, schema);
    }

    private HttpResponse<String> registerSchema(String subject, ObjectNode schema)
            throws IOException, InterruptedException {
        String body = JSON.writeValueAsString(Map.of("schema", schema.toString()));
        return send(request("/subjects/" + subject + "/versions")
                .header("Content-Type", "application/vnd.schemaregistry.v1+json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        HttpResponse<String> answer = send(request(path));
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        return JSON.readTree(answer.body());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                URI.create("http://" + registry.getHost() + ":" + registry.getMappedPort(8080) + REGISTRY_API + path));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    // The settings of the Compose file, with the test database's account in place of the variable
    // Compose reads from .env. The registry gets its password from the mounted secret only.
    private Map<String, String> registryEnvironment() {
        Map<String, String> environment = new HashMap<>(environmentOf("apicurio"));
        environment.put("APICURIO_DATASOURCE_USERNAME", database.getUsername());
        return environment;
    }

    // Where Compose mounts the only secret of the registry.
    @SuppressWarnings("unchecked")
    private static String registryPasswordFile() {
        List<String> secrets = (List<String>) composeService("apicurio").get("secrets");
        assertThat(secrets).containsExactly("apicurio_db_password");
        return "/run/secrets/" + secrets.getFirst();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> environmentOf(String service) {
        return (Map<String, String>) composeService(service).get("environment");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> composeService(String name) {
        try (Reader compose = Files.newBufferedReader(REPOSITORY.resolve("infra/docker-compose.yml"))) {
            Map<String, Object> services = (Map<String, Object>)
                    new Yaml().<Map<String, Object>>load(compose).get("services");
            Map<String, Object> service = (Map<String, Object>) services.get(name);
            assertThat(service).as("service " + name).isNotNull();
            return service;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
