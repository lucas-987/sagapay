package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Actuator lives on its own port: only health and the metrics are there, the metrics behind the
 * scraper credential.
 */
@AutoConfigureMetrics
@TestPropertySource(properties = "scraper.password=" + ManagementPortTest.SCRAPER_PASSWORD)
class ManagementPortTest extends GatewayTestBase {

    static final String SCRAPER_PASSWORD = "management-port-test-password";
    private static final String SCRAPER_BASIC = basic("scraper", SCRAPER_PASSWORD);

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes());
    }

    @LocalManagementPort
    private int managementPort;

    private HttpResponse<String> getFromManagementPort(String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + path))
                .GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return send(request.build());
    }

    private static void assertChallengedForTheScraperCredential(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Basic realm=\"metrics\"");
    }

    @Test
    void prometheusIsRefusedWithoutTheScraperCredential() throws Exception {
        assertChallengedForTheScraperCredential(getFromManagementPort("/actuator/prometheus", null));
    }

    @Test
    void prometheusIsRefusedToAUserToken() throws Exception {
        assertChallengedForTheScraperCredential(
                getFromManagementPort("/actuator/prometheus", "Bearer " + TestTokens.valid()));
    }

    @Test
    void prometheusIsRefusedToAWrongScraperPassword() throws Exception {
        assertChallengedForTheScraperCredential(
                getFromManagementPort("/actuator/prometheus", basic("scraper", "wrong")));
    }

    @Test
    void prometheusIsRefusedToAWrongScraperUsername() throws Exception {
        assertChallengedForTheScraperCredential(
                getFromManagementPort("/actuator/prometheus", basic("prometheus", SCRAPER_PASSWORD)));
    }

    @Test
    void prometheusAnswersTheScraper() throws Exception {
        HttpResponse<String> response = getFromManagementPort("/actuator/prometheus", SCRAPER_BASIC);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("jvm_memory_used_bytes");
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
        HttpResponse<String> response = getFromManagementPort(path, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(body);
    }

    @Test
    void healthReportsUpWithItsGroups() throws Exception {
        assertThat(getFromManagementPort("/actuator/health", null).body())
                .isEqualTo("{\"groups\":[\"liveness\",\"readiness\"],\"status\":\"UP\"}");
    }

    @Test
    void theDiscoveryPageListsOnlyHealthAndPrometheus() throws Exception {
        HttpResponse<String> response = getFromManagementPort("/actuator", SCRAPER_BASIC);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonMapper.builder()
                        .build()
                        .readTree(response.body())
                        .get("_links")
                        .propertyNames())
                .containsExactlyInAnyOrder("self", "health", "health-path", "prometheus");
    }

    @ParameterizedTest(name = "{0} is not served, even to the scraper")
    @ValueSource(strings = {"/actuator/metrics", "/actuator/info", "/actuator/env", "/actuator/gateway/routes"})
    void everyOtherEndpointIsNotServedEvenToTheScraper(String path) throws Exception {
        // Not exposed, so no management rule matches: the application's chain answers.
        assertThat(getFromManagementPort(path, SCRAPER_BASIC).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest(name = "{0} on the application port, with the scraper credential")
    @ValueSource(strings = {"/actuator/health", "/actuator/prometheus"})
    void theScraperCredentialIsNotAcceptedOnTheApplicationPort(String path) throws Exception {
        HttpRequest request = requestFor(path, null)
                .header("Authorization", SCRAPER_BASIC)
                .GET()
                .build();

        assertThat(send(request).statusCode()).isEqualTo(401);
    }
}
