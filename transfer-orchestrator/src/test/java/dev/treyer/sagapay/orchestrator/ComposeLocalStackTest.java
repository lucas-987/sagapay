package dev.treyer.sagapay.orchestrator;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.Construct;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * File lint of the compose files: who may reach the stack, what a Kafka client waits for and how
 * Compose knows an application answers. It proves the declared shape, not that the stack starts.
 */
class ComposeLocalStackTest {

    private static final Path INFRA =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra");

    private static final Set<String> MANAGEMENT_PORTS = Set.of("9080", "9081", "9082", "9083");

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> servicesOf(String file) throws IOException {
        try (Reader reader = Files.newBufferedReader(INFRA.resolve(file))) {
            Map<String, Object> compose = new Yaml(new ComposeTagsAsPlainValues()).load(reader);
            return (Map<String, Map<String, Object>>) compose.get("services");
        }
    }

    @SuppressWarnings("unchecked")
    private static Stream<String> portsOf(Map<String, Object> service) {
        return service.get("ports") instanceof List<?> ports ? ((List<String>) ports).stream() : Stream.empty();
    }

    /** Reads Compose's merge tags ({@code !reset}, {@code !override}) as the value they carry. */
    private static final class ComposeTagsAsPlainValues extends SafeConstructor {

        ComposeTagsAsPlainValues() {
            super(new LoaderOptions());
        }

        @Override
        protected Construct getConstructor(Node node) {
            if (node.getTag().getValue().startsWith("!")) {
                node.setTag(
                        switch (node.getNodeId()) {
                            case sequence -> Tag.SEQ;
                            case mapping -> Tag.MAP;
                            default -> Tag.STR;
                        });
            }
            return super.getConstructor(node);
        }
    }

    @Test
    void everyPublishedPortBindsTheLoopbackAddress() throws IOException {
        List<String> ports = Stream.concat(
                        servicesOf("docker-compose.yml").values().stream(),
                        servicesOf("docker-compose.frontend.yml").values().stream())
                .flatMap(ComposeLocalStackTest::portsOf)
                .toList();

        assertThat(ports).isNotEmpty().allMatch(port -> port.startsWith("127.0.0.1:"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyKafkaClientStartsOnceTheTopicsExist() throws IOException {
        Map<String, Map<String, Object>> services = servicesOf("docker-compose.yml");
        List<String> kafkaClients = services.entrySet().stream()
                .filter(service -> service.getValue().get("environment") instanceof Map<?, ?> environment
                        && environment.containsKey("SPRING_KAFKA_BOOTSTRAP_SERVERS"))
                .map(Map.Entry::getKey)
                .toList();

        assertThat(kafkaClients).containsExactlyInAnyOrder("transfer-orchestrator", "fraud-detection-service");
        assertThat(kafkaClients)
                .allSatisfy(client -> assertThat(
                                (Map<String, Object>) services.get(client).get("depends_on"))
                        .containsEntry("kafka-init", Map.of("condition", "service_completed_successfully")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSchemasAreRegisteredOnceTheTopicsExistAndBeforeAKafkaClientStarts() throws IOException {
        Map<String, Map<String, Object>> services = servicesOf("docker-compose.yml");

        assertThat((Map<String, Object>) services.get("apicurio-schema-init").get("depends_on"))
                .isEqualTo(Map.of(
                        "apicurio", Map.of("condition", "service_healthy"),
                        "kafka-init", Map.of("condition", "service_completed_successfully")));
        assertThat(List.of("transfer-orchestrator", "fraud-detection-service"))
                .allSatisfy(client -> assertThat(
                                (Map<String, Object>) services.get(client).get("depends_on"))
                        .containsEntry("apicurio-schema-init", Map.of("condition", "service_completed_successfully")));
    }

    @Test
    void theRegistrationStepRegistersThePublishedSchemaFiles() throws IOException {
        Map<String, Object> step = servicesOf("docker-compose.yml").get("apicurio-schema-init");

        assertThat(step.get("command"))
                .isEqualTo(List.of("node", "/scripts/registry/register-schemas.mjs", "/schemas"));
        assertThat(step.get("volumes"))
                .isEqualTo(List.of(
                        "./scripts/registry:/scripts/registry:ro", "../contracts/src/main/resources/avro:/schemas:ro"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theRegistryKeepsItsSchemasInItsOwnDatabaseWithTheCredentialOfThatDatabase() throws IOException {
        Map<String, Map<String, Object>> services = servicesOf("docker-compose.yml");
        Map<String, Object> database =
                (Map<String, Object>) services.get("postgres-apicurio").get("environment");

        assertThat((Map<String, Object>) services.get("apicurio").get("environment"))
                .containsEntry(
                        "APICURIO_DATASOURCE_URL",
                        "jdbc:postgresql://postgres-apicurio:5432/" + database.get("POSTGRES_DB"))
                .containsEntry("APICURIO_DATASOURCE_USERNAME", database.get("POSTGRES_USER"))
                .containsEntry("APICURIO_DATASOURCE_PASSWORD", database.get("POSTGRES_PASSWORD"));
    }

    @Test
    void theConnectorOfTheFraudOutboxIsCreatedOnceItsTableExistsAndBeforeATransferIsAccepted() throws IOException {
        Map<String, Map<String, Object>> services = servicesOf("docker-compose.yml");

        assertThat(services.get("kafka-connect").get("depends_on"))
                .isEqualTo(Map.of("kafka-init", Map.of("condition", "service_completed_successfully")));
        assertThat(services.get("fraud-outbox-init").get("depends_on"))
                .isEqualTo(Map.of("fraud-detection-service", Map.of("condition", "service_healthy")));
        assertThat(services.get("fraud-debezium-connector-init").get("depends_on"))
                .isEqualTo(Map.of(
                        "kafka-connect", Map.of("condition", "service_healthy"),
                        "fraud-outbox-init", Map.of("condition", "service_completed_successfully")));
        assertThat(services.get("transfer-orchestrator").get("depends_on"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("fraud-debezium-connector-init", Map.of("condition", "service_completed_successfully"));
    }

    // The broker creates no topic on first use: a heartbeat without its topic stalls the connector.
    @Test
    void theHeartbeatTopicOfTheFraudConnectorIsCreatedWithTheOtherTopics() throws IOException {
        assertThat(servicesOf("docker-compose.yml").get("kafka-init").get("command"))
                .asString()
                .contains("__debezium-heartbeat.fraud");
    }

    @Test
    void theFraudDatabaseLogsForReplicationAndBoundsTheLogASlotRetains() throws IOException {
        assertThat(servicesOf("docker-compose.yml").get("postgres-fraud").get("command"))
                .isEqualTo(List.of("postgres", "-c", "wal_level=logical", "-c", "max_slot_wal_keep_size=1GB"));
    }

    // The orchestrator creates its own outbox: the slot can only follow its start, and the public
    // entry waits for it.
    @Test
    void theConnectorOfTheOrchestratorOutboxIsCreatedOnceItsTableExistsAndBeforeTheGatewayServes() throws IOException {
        Map<String, Map<String, Object>> services = servicesOf("docker-compose.yml");

        assertThat(services.get("orchestrator-outbox-init"))
                .extracting(service -> service.get("depends_on"))
                .isEqualTo(Map.of("transfer-orchestrator", Map.of("condition", "service_healthy")));
        assertThat(services.get("orchestrator-debezium-connector-init"))
                .extracting(service -> service.get("depends_on"))
                .isEqualTo(Map.of(
                        "kafka-connect", Map.of("condition", "service_healthy"),
                        "orchestrator-outbox-init", Map.of("condition", "service_completed_successfully")));
        assertThat(services.get("api-gateway").get("depends_on"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry(
                        "orchestrator-debezium-connector-init", Map.of("condition", "service_completed_successfully"));
    }

    @Test
    void theHeartbeatTopicOfTheOrchestratorConnectorIsCreatedWithTheOtherTopics() throws IOException {
        assertThat(servicesOf("docker-compose.yml").get("kafka-init").get("command"))
                .asString()
                .contains("__debezium-heartbeat.orchestrator");
    }

    @Test
    void theOrchestratorDatabaseLogsForReplicationAndBoundsTheLogASlotRetains() throws IOException {
        assertThat(servicesOf("docker-compose.yml").get("postgres-orchestrator").get("command"))
                .isEqualTo(List.of("postgres", "-c", "wal_level=logical", "-c", "max_slot_wal_keep_size=1GB"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theServicesThatEncodeOrDecodeEventsReadTheRegistryOfTheStack() throws IOException {
        Map<String, Map<String, Object>> services = servicesOf("docker-compose.yml");

        assertThat(List.of("transfer-orchestrator", "fraud-detection-service"))
                .allSatisfy(service -> assertThat(
                                (Map<String, Object>) services.get(service).get("environment"))
                        .containsEntry("SCHEMA_REGISTRY_URL", "http://apicurio:8080/apis/registry/v3"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyServiceBuiltHereIsHealthyOnceItsHealthEndpointAnswersOnItsManagementPort() throws IOException {
        Map<String, Map<String, Object>> built = builtServices();

        assertThat(built.keySet())
                .containsExactly(
                        "api-gateway", "fraud-detection-service", "ledger-accounts-service", "transfer-orchestrator");
        Map<String, String> healthchecks = new TreeMap<>();
        built.forEach((name, service) -> healthchecks.put(
                name,
                ((Map<String, Object>) service.get("healthcheck")).get("test").toString()));
        assertThat(healthchecks)
                .containsOnly(
                        Map.entry("api-gateway", healthcheckOn(9080)),
                        Map.entry("fraud-detection-service", healthcheckOn(9083)),
                        Map.entry("ledger-accounts-service", healthcheckOn(9081)),
                        Map.entry("transfer-orchestrator", healthcheckOn(9082)));
    }

    private static String healthcheckOn(int managementPort) {
        return "[CMD-SHELL, wget -q -O /dev/null http://localhost:" + managementPort + "/actuator/health]";
    }

    @Test
    void noManagementPortIsPublishedToTheHost() throws IOException {
        List<String> ports = Stream.concat(
                        servicesOf("docker-compose.yml").values().stream(),
                        servicesOf("docker-compose.frontend.yml").values().stream())
                .flatMap(ComposeLocalStackTest::portsOf)
                .toList();

        assertThat(ports)
                .isNotEmpty()
                .noneMatch(port -> Stream.of(port.split(":")).anyMatch(MANAGEMENT_PORTS::contains));
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyServiceBuiltHereGetsTheScraperPasswordWithNoFallback() throws IOException {
        Map<String, Map<String, Object>> built = builtServices();

        assertThat(built.values())
                .allSatisfy(service -> assertThat((Map<String, Object>) service.get("environment"))
                        .containsEntry("SCRAPER_PASSWORD", "${SCRAPER_PASSWORD:?set SCRAPER_PASSWORD in .env}")
                        .containsEntry("SCRAPER_USERNAME", "${SCRAPER_USERNAME:-scraper}"));
    }

    private static Map<String, Map<String, Object>> builtServices() throws IOException {
        Map<String, Map<String, Object>> built = new TreeMap<>();
        servicesOf("docker-compose.yml").forEach((name, service) -> {
            // The images of the services of this repository are built from its root.
            if (service.get("build") instanceof Map<?, ?> build && "..".equals(build.get("context"))) {
                built.put(name, service);
            }
        });
        return built;
    }
}
