package dev.treyer.sagapay.orchestrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
 * File lint of the compose file and of {@code .env.example}: the credential reaches the services
 * that share it, with no fallback, and the ledger's gRPC port stays inside the network. It does not
 * prove that a service refuses to start without the credential (see {@code LedgerAuthPropertiesTest}).
 */
class ComposeCredentialsTest {

    private static final Path COMPOSE_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/docker-compose.yml");

    private static final Path ENV_EXAMPLE_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve(".env.example");

    private static final String PUBLIC_ISSUER = "http://localhost:8180/realms/sagapay";

    private static final String INTERNAL_JWKS = "http://keycloak:8180/realms/sagapay/protocol/openid-connect/certs";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> serviceOf(String service) throws IOException {
        try (Reader reader = Files.newBufferedReader(COMPOSE_FILE)) {
            Map<String, Object> compose = new Yaml().load(reader);
            return (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get(service);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> environmentOf(String service) throws IOException {
        try (Reader reader = Files.newBufferedReader(COMPOSE_FILE)) {
            Map<String, Object> compose = new Yaml().load(reader);
            Map<String, Object> services = (Map<String, Object>) compose.get("services");
            return (Map<String, Object>) ((Map<String, Object>) services.get(service)).get("environment");
        }
    }

    @Test
    void theOrchestratorGetsItsClientIdWithNoFallbackAndTheTlsTokenAddress() throws IOException {
        assertThat(environmentOf("transfer-orchestrator"))
                .containsEntry("ORCHESTRATOR_CLIENT_ID", "${ORCHESTRATOR_CLIENT_ID}")
                .containsEntry(
                        "OAUTH2_TOKEN_URI", "https://keycloak:8443/realms/sagapay/protocol/openid-connect/token");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theOrchestratorMountsItsOwnCertificatesAndNoOtherServices() throws IOException {
        assertThat((List<Object>) serviceOf("transfer-orchestrator").get("volumes"))
                .containsExactlyInAnyOrder(
                        "transfer-orchestrator-logs:/var/log/sagapay",
                        Map.of(
                                "type", "bind",
                                "source", "${SAGAPAY_CERTS_DIR:-./certs}/transfer-orchestrator",
                                "target", "/etc/sagapay/certs",
                                "read_only", true,
                                "bind", Map.of("create_host_path", false)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theLedgerMountsItsOwnCertificatesAndNoOtherServices() throws IOException {
        assertThat((List<Object>) serviceOf("ledger-accounts-service").get("volumes"))
                .containsExactlyInAnyOrder(
                        "${SAGAPAY_SEED_MANIFEST:-./seed/sample-manifest.json}:/seed/manifest.json:ro",
                        "ledger-accounts-service-logs:/var/log/sagapay",
                        Map.of(
                                "type", "bind",
                                "source", "${SAGAPAY_CERTS_DIR:-./certs}/ledger-accounts-service",
                                "target", "/etc/sagapay/certs",
                                "read_only", true,
                                "bind", Map.of("create_host_path", false)));
    }

    @Test
    void theLedgerChecksTokensAgainstTheRealmOfTheOrchestrator() throws IOException {
        Map<String, Object> ledger = environmentOf("ledger-accounts-service");
        Map<String, Object> orchestrator = environmentOf("transfer-orchestrator");

        assertThat(ledger.get("OAUTH2_ISSUER_URI")).isEqualTo(orchestrator.get("OAUTH2_ISSUER_URI"));
        assertThat(ledger.get("OAUTH2_JWK_SET_URI")).isEqualTo(orchestrator.get("OAUTH2_JWK_SET_URI"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"api-gateway", "ledger-accounts-service", "transfer-orchestrator"})
    void everyServiceChecksThePublicIssuerAndFetchesKeysAtTheInternalAddress(String service) throws IOException {
        assertThat(environmentOf(service))
                .containsEntry("OAUTH2_ISSUER_URI", PUBLIC_ISSUER)
                .containsEntry("OAUTH2_JWK_SET_URI", INTERNAL_JWKS);
    }

    @Test
    void keycloakNamesThePublicIssuerAsItsHostname() throws IOException {
        assertThat(environmentOf("keycloak")).containsEntry("KC_HOSTNAME", "http://localhost:8180");
    }

    @Test
    void theLedgerRunsWithoutLocalNoauthInCompose() throws IOException {
        assertThat(environmentOf("ledger-accounts-service")).containsEntry("SPRING_PROFILES_ACTIVE", "local");
    }

    @Test
    void theLedgerPublishesItsRestPortAndNotItsGrpcPort() throws IOException {
        assertThat(serviceOf("ledger-accounts-service").get("ports")).isEqualTo(List.of("127.0.0.1:8081:8081"));
    }

    @Test
    void theEnvExampleDeclaresAnEmptyScraperPassword() throws IOException {
        assertThat(Files.readAllLines(ENV_EXAMPLE_FILE)).contains("SCRAPER_PASSWORD=");
    }

    @Test
    void theEnvExampleDeclaresTheOrchestratorsClientId() throws IOException {
        assertThat(Files.readAllLines(ENV_EXAMPLE_FILE)).contains("ORCHESTRATOR_CLIENT_ID=transfer-orchestrator");
    }
}
