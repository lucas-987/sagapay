package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.FaultProxy;
import dev.treyer.sagapay.gateway.support.TestRedis;
import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The gateway whose Redis is reached through a relay that the test stops or stalls. */
@AutoConfigureMetrics
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "gateway.address-limit.exempt-addresses=127.0.0.0/8,::1")
class UserRateLimitOutageTest extends GatewayTestBase {

    private static final FaultProxy REDIS = FaultProxy.before(TestRedis.host(), TestRedis.port());
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final Duration NO_NOTICEABLE_DELAY = Duration.ofMillis(500);
    private static final String UNAVAILABLE = "redis unavailable, requests are accepted without a per-user limit";
    private static final String AVAILABLE_AGAIN = "redis available again, the per-user limit applies";

    enum Outage {
        STOPPED,
        SLOW
    }

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @DynamicPropertySource
    static void redisOfTheGateway(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", REDIS::port);
    }

    @BeforeEach
    void redisIsThere() {
        REDIS.resume();
        awaitTheLimit();
    }

    @AfterEach
    void restoreRedis() {
        REDIS.resume();
    }

    private void awaitTheLimit() {
        await().atMost(Duration.ofSeconds(40))
                .until(() -> statuses(newUser(), 12).contains(429));
        resetStubs();
    }

    private static String newUser() {
        return TestTokens.ofUser(UUID.randomUUID().toString());
    }

    private HttpResponse<String> exchange(HttpRequest request) {
        try {
            return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Integer> statuses(String token, int requests) {
        return IntStream.range(0, requests)
                .mapToObj(number -> exchange(requestFor("/v1/transfers", token)
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .timeout(Duration.ofSeconds(10))
                                .build())
                        .statusCode())
                .toList();
    }

    private void cause(Outage outage) throws IOException {
        if (outage == Outage.STOPPED) {
            REDIS.stop();
        } else {
            REDIS.stall();
        }
    }

    private HttpResponse<String> managementGet(String path) {
        String credential =
                Base64.getEncoder().encodeToString("scraper:test-scraper-password".getBytes(StandardCharsets.UTF_8));
        return exchange(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + path))
                .header("Authorization", "Basic " + credential)
                .build());
    }

    private double uncheckedRequests() {
        String prefix = "ratelimit_check_skipped_total{application=\"api-gateway\"} ";
        return managementGet("/actuator/prometheus")
                .body()
                .lines()
                .filter(line -> line.startsWith(prefix))
                .mapToDouble(line -> Double.parseDouble(line.substring(prefix.length())))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> limitLogs(CharSequence output) {
        JsonMapper mapper = JsonMapper.builder().build();
        return output.toString()
                .lines()
                .filter(line -> line.startsWith("{"))
                .map(mapper::readTree)
                .filter(line -> List.of(UNAVAILABLE, AVAILABLE_AGAIN)
                                .contains(line.path("message").asString())
                        || line.path("logger_name").asString().endsWith("RedisRateLimiter"))
                .map((JsonNode line) -> line.path("level").asString() + " "
                        + line.path("message").asString())
                .toList();
    }

    private static List<String> causesLogged(CharSequence output) {
        JsonMapper mapper = JsonMapper.builder().build();
        return output.toString()
                .lines()
                .filter(line -> line.startsWith("{"))
                .map(mapper::readTree)
                .filter(line -> UNAVAILABLE.equals(line.path("message").asString()))
                .map(line -> line.path("stack_trace").asString(""))
                .toList();
    }

    @Test
    void anErrorAnsweredByRedisAcceptsTheRequestAndIsLoggedWithItsCause(CapturedOutput output) {
        int linesBefore = limitLogs(output).size();
        int causesBefore = causesLogged(output).size();
        double before = uncheckedRequests();
        String subject = UUID.randomUUID().toString();
        // The script reads a string there: Redis answers it with an error.
        redis.opsForList()
                .leftPush("request_rate_limiter.{money-sending." + subject + "}.tokens", "not a count")
                .block();

        assertThat(statuses(TestTokens.ofUser(subject), 1)).containsExactly(200);

        assertThat(uncheckedRequests() - before).isEqualTo(1);
        assertThat(limitLogs(output).subList(linesBefore, limitLogs(output).size()))
                .containsExactly("WARN " + UNAVAILABLE);
        assertThat(causesLogged(output)
                        .subList(causesBefore, causesLogged(output).size()))
                .singleElement()
                .asString()
                .contains("WRONGTYPE");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "STOPPED, Currently not connected. Commands are rejected.",
        "SLOW, java.util.concurrent.TimeoutException"
    })
    void theLineOfAnOutageCarriesWhatFailed(Outage outage, String cause, CapturedOutput output) throws IOException {
        int causesBefore = causesLogged(output).size();
        cause(outage);

        statuses(newUser(), 3);

        assertThat(causesLogged(output)
                        .subList(causesBefore, causesLogged(output).size()))
                .singleElement()
                .asString()
                .contains(cause);
    }

    @ParameterizedTest
    @EnumSource(Outage.class)
    void whileRedisDoesNotAnswerEveryRequestIsAcceptedWithoutNoticeableDelayAndCounted(Outage outage)
            throws IOException {
        double before = uncheckedRequests();
        cause(outage);
        String user = newUser();

        for (int request = 0; request < 15; request++) {
            long start = System.nanoTime();
            assertThat(statuses(user, 1)).containsExactly(200);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(NO_NOTICEABLE_DELAY);
        }

        assertThat(uncheckedRequests() - before).isEqualTo(15);
    }

    @ParameterizedTest
    @EnumSource(Outage.class)
    void theOutageAndTheRecoveryAreEachLoggedOnce(Outage outage, CapturedOutput output) throws IOException {
        int alreadyLogged = limitLogs(output).size();
        cause(outage);
        statuses(newUser(), 3);

        assertThat(limitLogs(output).subList(alreadyLogged, limitLogs(output).size()))
                .containsExactly("WARN " + UNAVAILABLE);

        REDIS.resume();
        awaitTheLimit();
        assertThat(limitLogs(output).subList(alreadyLogged, limitLogs(output).size()))
                .containsExactly("WARN " + UNAVAILABLE, "INFO " + AVAILABLE_AGAIN);
    }

    @Test
    void theGatewayStaysHealthyWhileRedisIsStopped() throws IOException {
        REDIS.stop();

        HttpResponse<String> health = managementGet("/actuator/health");

        assertThat(health.statusCode()).isEqualTo(200);
    }
}
