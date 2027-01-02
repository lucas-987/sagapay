package dev.treyer.sagapay.orchestrator;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The containers of {@link TestcontainersConfiguration}, with the outbox published by Kafka Connect
 * as the local stack deploys it: the database settings, the image of Kafka Connect and its worker
 * settings are read from the Compose file. For the tests that need a stored event to reach Kafka.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PublishingTestcontainersConfiguration {

    private static final Path COMPOSE_FILE = Path.of("../infra/docker-compose.yml");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> composeServiceOf(String name) throws IOException {
        try (Reader reader = Files.newBufferedReader(COMPOSE_FILE)) {
            Map<String, Object> compose = new Yaml().load(reader);
            return (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get(name);
        }
    }

    @Bean(destroyMethod = "close")
    Network publicationNetwork() {
        return Network.newNetwork();
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer(Network publicationNetwork) {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"))
                .withNetwork(publicationNetwork)
                .withListener("kafka:19092");
    }

    @Bean
    @ServiceConnection
    @SuppressWarnings("unchecked")
    PostgreSQLContainer postgresContainer(Network publicationNetwork) throws IOException {
        PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
                .withNetwork(publicationNetwork)
                .withNetworkAliases("postgres-orchestrator")
                .withDatabaseName("orchestrator_svc");
        List<String> command =
                (List<String>) composeServiceOf("postgres-orchestrator").get("command");
        if (command != null) {
            postgres.setCommand(command.toArray(String[]::new));
        }
        return postgres;
    }

    @Bean
    @SuppressWarnings("unchecked")
    GenericContainer<?> connectContainer(Network publicationNetwork, KafkaContainer kafkaContainer) throws IOException {
        Map<String, Object> service = composeServiceOf("kafka-connect");
        // The image Compose builds for this service.
        GenericContainer<?> worker = new GenericContainer<>(new ImageFromDockerfile()
                        .withFileFromPath(".", Path.of("../infra/debezium"))
                        .withBuildArg("DEBEZIUM_IMAGE", (String)
                                ((Map<?, ?>) ((Map<?, ?>) service.get("build")).get("args")).get("DEBEZIUM_IMAGE")))
                .withNetwork(publicationNetwork)
                .withExposedPorts(8083)
                .waitingFor(Wait.forHttp("/connectors").forPort(8083));
        ((Map<String, Object>) service.get("environment"))
                .forEach((name, value) -> worker.withEnv(name, String.valueOf(value)));
        // The deployment keeps the default, minutes during which a worker that left its group
        // during an outage does not take its connector back: longer than a test waits.
        return worker.withEnv("CONNECT_SCHEDULED_REBALANCE_MAX_DELAY_MS", "1000")
                .withEnv("BOOTSTRAP_SERVERS", "kafka:19092")
                .withCopyToContainer(
                        Transferable.of(OutboxDeployment.CONNECTOR_PASSWORD),
                        "/run/secrets/orchestrator_connector_password");
    }

    @Bean
    OutboxDeployment outboxDeployment(PostgreSQLContainer postgresContainer, GenericContainer<?> connectContainer) {
        return new OutboxDeployment(postgresContainer, connectContainer);
    }

    @Bean
    DynamicPropertyRegistrar schemaRegistryOfTheTests() {
        return registry -> registry.add("schema-registry.url", SchemaRegistryContainer::url);
    }
}
