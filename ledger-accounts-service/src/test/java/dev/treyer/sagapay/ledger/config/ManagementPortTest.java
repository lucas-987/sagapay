package dev.treyer.sagapay.ledger.config;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.security.TestJwtConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Actuator lives on its own port: only health and the metrics are there, the metrics behind the
 * scraper credential.
 */
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMetrics
@TestPropertySource(
        properties = {"spring.grpc.server.port=0", "scraper.password=" + ManagementPortTest.SCRAPER_PASSWORD})
class ManagementPortTest {

    static final String SCRAPER_PASSWORD = "management-port-test-password";
    private static final String SCRAPER_BASIC = basic("scraper", SCRAPER_PASSWORD);

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes());
    }

    @LocalServerPort
    private int applicationPort;

    @LocalManagementPort
    private int managementPort;

    private HttpResponse<String> get(int port, String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertChallengedForTheScraperCredential(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Basic realm=\"metrics\"");
    }

    @Test
    void prometheusIsRefusedWithoutTheScraperCredential() throws Exception {
        assertChallengedForTheScraperCredential(get(managementPort, "/actuator/prometheus", null));
    }

    @Test
    void prometheusIsRefusedToAUserToken() throws Exception {
        assertChallengedForTheScraperCredential(get(
                managementPort,
                "/actuator/prometheus",
                "Bearer "
                        + TestTokens.token()
                                .subject(UUID.randomUUID().toString())
                                .build()));
    }

    @Test
    void prometheusIsRefusedToAWrongScraperPassword() throws Exception {
        assertChallengedForTheScraperCredential(get(managementPort, "/actuator/prometheus", basic("scraper", "wrong")));
    }

    @Test
    void prometheusIsRefusedToAWrongScraperUsername() throws Exception {
        assertChallengedForTheScraperCredential(
                get(managementPort, "/actuator/prometheus", basic("prometheus", SCRAPER_PASSWORD)));
    }

    @Test
    void prometheusAnswersTheScraper() throws Exception {
        HttpResponse<String> response = get(managementPort, "/actuator/prometheus", SCRAPER_BASIC);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("application=\"ledger-accounts-service\"");
    }

    @ParameterizedTest(name = "{0} is open")
    @CsvSource(
            delimiter = '|',
            value = {
                "/actuator/health|{\"groups\":[\"liveness\",\"readiness\"],\"status\":\"UP\"}",
                "/actuator/health/liveness|{\"status\":\"UP\"}",
                "/actuator/health/readiness|{\"status\":\"UP\"}"
            })
    void healthIsOpenOnTheManagementPort(String path, String body) throws Exception {
        HttpResponse<String> response = get(managementPort, path, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(body);
    }

    @Test
    void theDiscoveryPageListsOnlyHealthAndPrometheus() throws Exception {
        HttpResponse<String> response = get(managementPort, "/actuator", SCRAPER_BASIC);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonMapper.builder()
                        .build()
                        .readTree(response.body())
                        .get("_links")
                        .propertyNames())
                .containsExactlyInAnyOrder("self", "health", "health-path", "prometheus");
    }

    @ParameterizedTest(name = "{0} is not served, even to the scraper")
    @ValueSource(strings = {"/actuator/metrics", "/actuator/info", "/actuator/env", "/actuator/beans"})
    void everyOtherEndpointIsNotServedEvenToTheScraper(String path) throws Exception {
        // Not exposed, so no management rule matches: the application's chain answers.
        assertThat(get(managementPort, path, SCRAPER_BASIC).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest(name = "{0} on the application port")
    @ValueSource(strings = {"/actuator/health", "/actuator/prometheus"})
    void theApplicationPortNoLongerServesActuator(String path) throws Exception {
        assertThat(get(applicationPort, path, null).statusCode()).isEqualTo(401);
        assertThat(get(
                                applicationPort,
                                path,
                                "Bearer "
                                        + TestTokens.token()
                                                .subject(UUID.randomUUID().toString())
                                                .build())
                        .statusCode())
                .isEqualTo(403);
    }

    @ParameterizedTest(name = "{0} on the application port, with the scraper credential")
    @ValueSource(strings = {"/actuator/health", "/actuator/prometheus"})
    void theScraperCredentialIsNotAcceptedOnTheApplicationPort(String path) throws Exception {
        assertThat(get(applicationPort, path, SCRAPER_BASIC).statusCode()).isEqualTo(401);
    }
}
