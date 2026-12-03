package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * File lint of the compose file: what a Kafka client waits for. It proves the declared shape, not
 * that the stack starts.
 */
class ComposeLocalStackTest {

    private static final Path INFRA =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra");

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> servicesOf(String file) throws IOException {
        try (Reader reader = Files.newBufferedReader(INFRA.resolve(file))) {
            Map<String, Object> compose = new Yaml().load(reader);
            return (Map<String, Map<String, Object>>) compose.get("services");
        }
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
}
