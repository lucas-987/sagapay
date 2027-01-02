package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.ManualNanoClock;
import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The limit per address on a real port, with a clock the test moves. Each test calls from loopback
 * addresses of its own, since the context and its counters are shared by the class.
 */
@AutoConfigureMetrics
@ExtendWith(OutputCaptureExtension.class)
@Import(ManualNanoClock.Configuration.class)
@TestPropertySource(
        properties = {
            "gateway.address-limit.requests-per-second=1",
            "gateway.address-limit.burst=3",
            "gateway.address-limit.refusal-log-interval-ms=5000",
            "gateway.address-limit.exempt-addresses=127.0.3.1"
        })
class AddressRateLimitTest extends GatewayTestBase {

    private static final String PROBLEM_OF_THE_WALLET =
            "{\"detail\":\"too many requests from this address, retry later\","
                    + "\"instance\":\"/v1/wallet\",\"status\":429,\"title\":\"Too Many Requests\","
                    + "\"code\":\"TOO_MANY_REQUESTS\"}";

    @Autowired
    private ManualNanoClock clock;

    @LocalManagementPort
    private int managementPort;

    private HttpResponse<String> sendFrom(String address, HttpRequest request)
            throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newBuilder()
                .localAddress(InetAddress.ofLiteral(address))
                .build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpRequest wallet(String token, String... forwardedFor) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/wallet"));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        for (String entry : forwardedFor) {
            request.header("X-Forwarded-For", entry);
        }
        return request.build();
    }

    private List<Integer> statusesFrom(String address, HttpRequest request, int requests) {
        return IntStream.range(0, requests)
                .mapToObj(number -> {
                    try {
                        return sendFrom(address, request).statusCode();
                    } catch (IOException | InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                })
                .toList();
    }

    static Stream<String> tokens() {
        return Stream.of(TestTokens.valid(), TestTokens.withABadSignature(), "not-a-token", null);
    }

    @ParameterizedTest
    @MethodSource("tokens")
    void aboveTheLimitAnyRequestReceivesTheProblemWithRetryAfter(String token) throws Exception {
        clock.advance(Duration.ofMinutes(1));
        statusesFrom("127.0.1.1", wallet(TestTokens.valid()), 3);

        HttpResponse<String> response = sendFrom("127.0.1.1", wallet(token));

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().allValues("Content-Type")).containsExactly("application/problem+json");
        assertThat(response.headers().allValues("Retry-After")).containsExactly("1");
        assertThat(response.headers().allValues("WWW-Authenticate")).isEmpty();
        assertThat(response.body()).isEqualTo(PROBLEM_OF_THE_WALLET);
    }

    @Test
    void theLastRequestOfTheBurstIsAcceptedAndTheNextRefusedUntilAPauseHasPassed() throws Exception {
        assertThat(statusesFrom("127.0.1.2", wallet(TestTokens.valid()), 4)).containsExactly(200, 200, 200, 429);
        assertThat(LEDGER.received()).hasSize(3);

        clock.advance(Duration.ofSeconds(1));

        assertThat(statusesFrom("127.0.1.2", wallet(TestTokens.valid()), 2)).containsExactly(200, 429);
    }

    @Test
    void anotherAddressIsNotAffected() throws Exception {
        statusesFrom("127.0.1.3", wallet(TestTokens.valid()), 4);

        assertThat(sendFrom("127.0.1.4", wallet(TestTokens.valid())).statusCode())
                .isEqualTo(200);
    }

    @Test
    void aRefusedAddressIsLoggedOnceHoweverManyRequestsAreRefused(CapturedOutput output) {
        assertThat(statusesFrom("127.0.1.7", wallet(TestTokens.valid()), 6))
                .containsExactly(200, 200, 200, 429, 429, 429);

        List<JsonNode> refusals = output.getOut()
                .lines()
                .filter(line -> line.startsWith("{"))
                .map(line -> JsonMapper.builder().build().readTree(line))
                .filter(line -> line.path("client.address").asString("").equals("127.0.1.7"))
                .toList();

        assertThat(refusals).singleElement().satisfies(line -> {
            assertThat(line.path("level").asString()).isEqualTo("WARN");
            assertThat(line.path("message").asString()).isEqualTo("requests refused, address above its limit");
            assertThat(line.path("logger_name").asString())
                    .isEqualTo("dev.treyer.sagapay.gateway.filter.RefusedAddressLog");
        });
    }

    @Test
    void aRefusedAddressIsLoggedAgainOnceTheConfiguredIntervalHasPassed(CapturedOutput output) {
        statusesFrom("127.0.1.8", wallet(TestTokens.valid()), 4);
        clock.advance(Duration.ofSeconds(5));

        assertThat(statusesFrom("127.0.1.8", wallet(TestTokens.valid()), 4)).containsExactly(200, 200, 200, 429);

        assertThat(output.getOut()
                        .lines()
                        .filter(line -> line.startsWith("{"))
                        .map(line -> JsonMapper.builder().build().readTree(line))
                        .filter(line -> line.path("client.address").asString("").equals("127.0.1.8")))
                .hasSize(2);
    }

    @Test
    void theExemptAddressIsNeverRefused() {
        assertThat(statusesFrom("127.0.3.1", wallet(TestTokens.valid()), 10))
                .containsOnly(200)
                .hasSize(10);
    }

    @Test
    void anInventedForwardingHeaderDoesNotChangeTheAddressOfAClient() {
        List<Integer> statuses = IntStream.range(0, 4)
                .mapToObj(number -> statusesFrom("127.0.1.5", wallet(TestTokens.valid(), "198.51.100." + number), 1)
                        .getFirst())
                .toList();

        assertThat(statuses).containsExactly(200, 200, 200, 429);
    }

    @Test
    void theManagementPortIsNotLimited() throws Exception {
        statusesFrom("127.0.1.6", wallet(TestTokens.valid()), 4);

        for (String path : List.of("/actuator/health", "/actuator/env")) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + path))
                    .build();
            assertThat(statusesFrom("127.0.1.6", request, 10))
                    .containsOnly(path.endsWith("health") ? 200 : 401)
                    .hasSize(10);
        }
    }
}
