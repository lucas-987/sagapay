package dev.treyer.sagapay.gateway;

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
 * File lint of the compose entry and of the image: it proves the declared shape, not that the
 * stack starts and the gateway turns healthy.
 */
class ComposeGatewayTest {

    private static final Path REPOSITORY_ROOT =
            Paths.get(System.getProperty("user.dir")).getParent();

    @SuppressWarnings("unchecked")
    private static Map<String, Object> services() throws IOException {
        try (Reader reader = Files.newBufferedReader(REPOSITORY_ROOT.resolve("infra/docker-compose.yml"))) {
            Map<String, Object> compose = new Yaml().load(reader);
            return (Map<String, Object>) compose.get("services");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> gateway() throws IOException {
        return (Map<String, Object>) services().get("api-gateway");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> environmentOf(String service) throws IOException {
        return (Map<String, Object>) ((Map<String, Object>) services().get(service)).get("environment");
    }

    @Test
    void theGatewayIsPublishedOnPort8080ByDefaultWithAnOverridableHostSide() throws IOException {
        assertThat(gateway().get("ports")).isEqualTo(List.of("127.0.0.1:${GATEWAY_HOST_PORT:-8080}:8080"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theOnlyStoreOfTheGatewayIsARedisOfItsOwnForItsCounters() throws IOException {
        // Its log files are the only thing it keeps itself.
        assertThat(gateway().get("volumes")).isEqualTo(List.of("api-gateway-logs:/var/log/sagapay"));
        Map<String, Object> store = (Map<String, Object>) services().get("redis-gateway");
        assertThat(store.get("image")).isEqualTo("redis:7.4-alpine");
        assertThat(store.get("ports")).isEqualTo(List.of("127.0.0.1:6380:6379"));
        // The counters live a few seconds: nothing of them is written to disk.
        assertThat(store.get("command")).isEqualTo(List.of("redis-server", "--save", "", "--appendonly", "no"));
        assertThat(environmentOf("api-gateway"))
                .containsEntry("SPRING_DATA_REDIS_HOST", "redis-gateway")
                .containsEntry("SPRING_DATA_REDIS_PORT", 6379);
        assertThat(environmentOf("fraud-detection-service")).containsEntry("SPRING_DATA_REDIS_HOST", "redis");
    }

    @Test
    void theGatewayChecksTokensAgainstTheRealmOfTheServices() throws IOException {
        Map<String, Object> environment = environmentOf("api-gateway");

        assertThat(environment.get("OAUTH2_ISSUER_URI"))
                .isEqualTo(environmentOf("transfer-orchestrator").get("OAUTH2_ISSUER_URI"))
                .isEqualTo(environmentOf("ledger-accounts-service").get("OAUTH2_ISSUER_URI"));
        assertThat(environment.get("OAUTH2_JWK_SET_URI"))
                .isEqualTo(environmentOf("transfer-orchestrator").get("OAUTH2_JWK_SET_URI"))
                .isEqualTo(environmentOf("ledger-accounts-service").get("OAUTH2_JWK_SET_URI"));
    }

    @Test
    void theGatewayRoutesToTheServicesOfTheNetwork() throws IOException {
        assertThat(environmentOf("api-gateway"))
                .containsEntry("ORCHESTRATOR_URI", "http://transfer-orchestrator:8082")
                .containsEntry("LEDGER_URI", "http://ledger-accounts-service:8081");
    }

    @Test
    void theGatewayStartsOnceKeycloakItsRedisItsServicesAreHealthyAndTheOutboxSlotExists() throws IOException {
        Map<String, Object> healthy = Map.of("condition", "service_healthy");

        assertThat(gateway().get("depends_on"))
                .isEqualTo(Map.of(
                        "keycloak",
                        healthy,
                        "redis-gateway",
                        healthy,
                        "transfer-orchestrator",
                        healthy,
                        "ledger-accounts-service",
                        healthy,
                        "orchestrator-debezium-connector-init",
                        Map.of("condition", "service_completed_successfully")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGatewayIsHealthyWhenItsOpenHealthEndpointAnswers() throws IOException {
        Map<String, Object> healthcheck = (Map<String, Object>) gateway().get("healthcheck");

        assertThat(healthcheck.get("test").toString()).contains("http://localhost:9080/actuator/health");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGatewayImageIsBuiltFromItsOwnDockerfileWithTheMavenMirrorArgument() throws IOException {
        Map<String, Object> build = (Map<String, Object>) gateway().get("build");
        String dockerfile =
                Files.readString(REPOSITORY_ROOT.resolve(build.get("dockerfile").toString()));

        assertThat(build.get("dockerfile")).isEqualTo("api-gateway/Dockerfile");
        assertThat((Map<String, Object>) build.get("args")).containsKey("MAVEN_MIRROR_URL");
        assertThat(dockerfile).contains("ARG MAVEN_MIRROR_URL=").contains("EXPOSE 8080");
    }
}
