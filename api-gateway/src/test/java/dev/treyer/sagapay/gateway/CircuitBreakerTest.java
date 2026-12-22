package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.filter.PassThroughCircuitBreakerGatewayFilterFactory;
import dev.treyer.sagapay.gateway.support.StubService;
import dev.treyer.sagapay.gateway.support.TestTokens;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.ConfigurationNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.TestPropertySource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * A small window, so that a few calls open a breaker, and a wait long enough for a test to observe
 * it open.
 */
@AutoConfigureMetrics
@TestPropertySource(
        properties = {
            "resilience4j.circuitbreaker.configs.route.sliding-window-size=4",
            "resilience4j.circuitbreaker.configs.route.minimum-number-of-calls=4",
            "resilience4j.circuitbreaker.configs.route.failure-rate-threshold=50",
            "resilience4j.circuitbreaker.configs.route.wait-duration-in-open-state=1500ms",
            "resilience4j.circuitbreaker.configs.route.permitted-number-of-calls-in-half-open-state=2",
            "gateway.ledger-timeout-ms=" + CircuitBreakerTest.TIMEOUT_MILLIS,
            "gateway.transfers-timeout-ms=" + CircuitBreakerTest.TIMEOUT_MILLIS,
            "scraper.password=" + CircuitBreakerTest.SCRAPER_PASSWORD
        })
class CircuitBreakerTest extends GatewayTestBase {

    static final int TIMEOUT_MILLIS = 2000;
    static final String SCRAPER_PASSWORD = "circuit-breaker-test-password";

    private static final int CALLS_THAT_OPEN = 4;
    private static final String SERVICE_ERROR = "{\"code\":\"INTERNAL_ERROR\"}";

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @Autowired
    private PassThroughCircuitBreakerGatewayFilterFactory breakerFilters;

    @LocalManagementPort
    private int managementPort;

    @BeforeEach
    void closeTheBreakers() {
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    static Stream<Arguments> guardedRoutes() {
        return Stream.of(
                Arguments.of("/v1/wallet", "/v1/wallet", LEDGER, "ledger"),
                Arguments.of("/v1/wallet/postings?limit=5", "/v1/wallet/postings", LEDGER, "ledger"),
                Arguments.of("/v1/accounts:lookup?handle=ines", "/v1/accounts:lookup", LEDGER, "ledger"),
                Arguments.of("/v1/transfers", "/v1/transfers", TRANSFERS, "transfers"),
                Arguments.of(
                        "/v1/transfers/9f0c1e2a-0000-4000-8000-000000000001",
                        "/v1/transfers/9f0c1e2a-0000-4000-8000-000000000001",
                        TRANSFERS,
                        "transfers"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("guardedRoutes")
    @Tag("M6-S13")
    @DisplayName("A service that keeps failing is no longer called")
    void aServiceThatKeepsFailingIsNoLongerCalled(String path, String instance, StubService service, String breaker)
            throws Exception {
        answerWithStatus(service, 500);

        for (int call = 0; call < CALLS_THAT_OPEN; call++) {
            HttpResponse<String> passedOn = get(path, TestTokens.valid());
            assertThat(passedOn.statusCode()).isEqualTo(500);
            assertThat(passedOn.body()).isEqualTo(SERVICE_ERROR);
        }
        HttpResponse<String> refused = get(path, TestTokens.valid());

        assertUnavailable(refused, instance);
        assertThat(service.received()).hasSize(CALLS_THAT_OPEN);
        assertThat(state(breaker)).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    @Tag("M6-S14")
    @DisplayName("A transfer submitted while the transfer service is unavailable is not sent to it")
    void aTransferSubmittedWhileTheBreakerIsOpenDoesNotReachTheOrchestrator() throws Exception {
        open("transfers", TRANSFERS, "/v1/transfers");
        HttpRequest submission = requestFor("/v1/transfers", TestTokens.valid())
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "00000000-0000-0000-0000-000000000001")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();

        HttpResponse<String> response = send(submission);

        assertUnavailable(response, "/v1/transfers");
        assertThat(TRANSFERS.received()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = {501, 502, 503, 504, 599})
    void everyServerErrorStatusCountsAsAFailure(int status) throws Exception {
        answerWithStatus(LEDGER, status);

        for (int call = 0; call < CALLS_THAT_OPEN; call++) {
            assertThat(get("/v1/wallet", TestTokens.valid()).statusCode()).isEqualTo(status);
        }

        assertThat(state("ledger")).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = {400, 401, 403, 404, 409, 422, 429})
    @Tag("M6-S15")
    @DisplayName("A client's own mistakes never make a service unavailable")
    void aClientErrorNeverOpensTheBreaker(int status) throws Exception {
        answerWithStatus(LEDGER, status);

        for (int call = 0; call < 3 * CALLS_THAT_OPEN; call++) {
            assertThat(get("/v1/wallet", TestTokens.valid()).statusCode()).isEqualTo(status);
        }

        assertThat(state("ledger")).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(LEDGER.received()).hasSize(3 * CALLS_THAT_OPEN);
    }

    @ParameterizedTest(name = "{0} failures then {1} successes: {2}")
    @MethodSource("shares")
    void theBreakerOpensOnceTheShareOfFailuresIsReached(int failures, int successes, CircuitBreaker.State expected)
            throws Exception {
        answerWithStatus(LEDGER, 500);
        for (int call = 0; call < failures; call++) {
            get("/v1/wallet", TestTokens.valid());
        }
        LEDGER.reset();
        for (int call = 0; call < successes; call++) {
            get("/v1/wallet", TestTokens.valid());
        }

        assertThat(state("ledger")).isEqualTo(expected);
    }

    static Stream<Arguments> shares() {
        return Stream.of(
                Arguments.of(3, 0, CircuitBreaker.State.CLOSED),
                Arguments.of(1, 3, CircuitBreaker.State.CLOSED),
                Arguments.of(2, 2, CircuitBreaker.State.OPEN));
    }

    @Test
    void aCallTheServiceDropsCountsAsAFailure() throws Exception {
        LEDGER.answerWith((request, response) -> {
            response.withConnection(connection -> connection.channel().close());
            return Mono.never();
        });

        for (int call = 0; call < CALLS_THAT_OPEN; call++) {
            assertThat(get("/v1/wallet", TestTokens.valid()).statusCode()).isEqualTo(500);
        }

        assertUnavailable(get("/v1/wallet", TestTokens.valid()), "/v1/wallet");
    }

    @Test
    @Tag("M6-S16")
    @DisplayName("A late answer is not waited for and counts as a failure")
    void aCallSlowerThanTheRouteTimeoutIsAnsweredInTimeAndCountsAsAFailure() throws Exception {
        answerAfter(LEDGER, Duration.ofMillis(3L * TIMEOUT_MILLIS));

        for (int call = 0; call < CALLS_THAT_OPEN; call++) {
            long start = System.nanoTime();
            assertThat(get("/v1/wallet", TestTokens.valid()).statusCode()).isEqualTo(504);
            assertThat(Duration.ofNanos(System.nanoTime() - start))
                    .isBetween(Duration.ofMillis(TIMEOUT_MILLIS), Duration.ofMillis(2L * TIMEOUT_MILLIS));
        }

        assertUnavailable(get("/v1/wallet", TestTokens.valid()), "/v1/wallet");
        assertThat(LEDGER.received()).hasSize(CALLS_THAT_OPEN);
    }

    @Test
    void aCallWithinTheRouteTimeoutIsNotCutByTheBreaker() throws Exception {
        answerAfter(LEDGER, Duration.ofMillis(TIMEOUT_MILLIS * 3L / 4));

        HttpResponse<String> response = get("/v1/wallet", TestTokens.valid());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("late");
    }

    @Test
    @Tag("M6-S19")
    @DisplayName("An unavailable ledger does not stop transfer requests")
    void anOpenLedgerBreakerDoesNotRefuseATransferRequest() throws Exception {
        open("ledger", LEDGER, "/v1/wallet");

        HttpResponse<String> response = get("/v1/transfers", TestTokens.valid());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(TRANSFERS.name());
    }

    @Test
    void anOpenTransferBreakerDoesNotRefuseTheActivityStream() throws Exception {
        open("transfers", TRANSFERS, "/v1/transfers");

        HttpResponse<String> response = get("/v1/activity:stream", TestTokens.valid());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(TRANSFERS.name());
    }

    @Test
    @Tag("M6-S17")
    @DisplayName("A service is called normally again once its trial calls succeed")
    void theBreakerClosesOnceTheTrialCallsSucceed() throws Exception {
        open("ledger", LEDGER, "/v1/wallet");

        await().atMost(Duration.ofSeconds(10))
                .until(() -> get("/v1/wallet", TestTokens.valid()).statusCode() == 200);
        assertThat(state("ledger")).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        assertThat(get("/v1/wallet", TestTokens.valid()).statusCode()).isEqualTo(200);

        assertThat(state("ledger")).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(LEDGER.received()).hasSize(2);
    }

    @Test
    @Tag("M6-S18")
    @DisplayName("A service whose trial calls fail is left alone again")
    void theBreakerOpensAgainWhenTheTrialCallsFail() throws Exception {
        open("ledger", LEDGER, "/v1/wallet");
        answerWithStatus(LEDGER, 500);

        await().atMost(Duration.ofSeconds(10))
                .until(() -> get("/v1/wallet", TestTokens.valid()).statusCode() == 500);
        assertThat(get("/v1/wallet", TestTokens.valid()).statusCode()).isEqualTo(500);

        assertUnavailable(get("/v1/wallet", TestTokens.valid()), "/v1/wallet");
        assertThat(LEDGER.received()).hasSize(2);
    }

    @Test
    void manyCallsAtOnceAreAllPassedOn() throws Exception {
        answerAfter(LEDGER, Duration.ofMillis(TIMEOUT_MILLIS / 4));
        HttpRequest request = requestFor("/v1/wallet", TestTokens.valid()).GET().build();
        HttpClient client = HttpClient.newHttpClient();

        List<Integer> statuses = Stream.generate(() -> client.sendAsync(request, HttpResponse.BodyHandlers.ofString()))
                .limit(40)
                .toList()
                .stream()
                .map(call -> call.join().statusCode())
                .toList();

        assertThat(statuses).hasSize(40).containsOnly(200);
        assertThat(state("ledger")).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @Tag("M6-S20")
    @DisplayName("A client that does not finish sending never makes a service unavailable")
    void anUploadTheClientNeverFinishesDoesNotCountAgainstTheService() throws Exception {
        List<CompletableFuture<TimedAnswer>> uploads = Stream.generate(
                        () -> CompletableFuture.supplyAsync(this::timeUnfinishedTransfer))
                .limit(2L * CALLS_THAT_OPEN)
                .toList();

        assertThat(uploads).allSatisfy(upload -> {
            assertThat(upload.join().statusLine()).isEqualTo("HTTP/1.1 504 Gateway Timeout");
            assertThat(upload.join().waited()).isGreaterThanOrEqualTo(Duration.ofMillis(TIMEOUT_MILLIS));
        });
        assertThat(state("transfers")).isEqualTo(CircuitBreaker.State.CLOSED);
        TRANSFERS.reset();
        assertThat(get("/v1/transfers", TestTokens.valid()).statusCode()).isEqualTo(200);
        assertThat(TRANSFERS.received()).hasSize(1);
    }

    @Test
    void anUnfinishedUploadDoesNotUseUpATrialCall() throws Exception {
        CircuitBreaker breaker = circuitBreakers.circuitBreaker("transfers");
        breaker.transitionToOpenState();
        breaker.transitionToHalfOpenState();

        assertThat(submitUnfinishedTransfer()).isEqualTo("HTTP/1.1 504 Gateway Timeout");
        get("/v1/transfers", TestTokens.valid());
        get("/v1/transfers", TestTokens.valid());

        assertThat(state("transfers")).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    private record TimedAnswer(String statusLine, Duration waited) {}

    private TimedAnswer timeUnfinishedTransfer() {
        long start = System.nanoTime();
        String statusLine = submitUnfinishedTransfer();
        return new TimedAnswer(statusLine, Duration.ofNanos(System.nanoTime() - start));
    }

    /**
     * Declares a body, sends only its first byte and returns the status line of the answer. A socket,
     * since the JDK client does not hand over an answer before it has sent the whole body.
     */
    private String submitUnfinishedTransfer() {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(4 * TIMEOUT_MILLIS);
            String request = "POST /v1/transfers HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                    + TestTokens.valid() + "\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                    .readLine();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void aBodyTheClientAbandonsDoesNotCountAgainstTheService() {
        PassThroughCircuitBreakerGatewayFilterFactory.Config config =
                new PassThroughCircuitBreakerGatewayFilterFactory.Config("transfers");
        IOException abandoned = new IOException("connection reset by the client");
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/v1/transfers").body(Flux.error(abandoned)));

        Mono<Void> call = breakerFilters
                .apply(config)
                .filter(exchange, forwarded -> forwarded.getRequest().getBody().then());

        assertThatThrownBy(call::block).hasCause(abandoned);
        CircuitBreaker.Metrics metrics =
                circuitBreakers.circuitBreaker("transfers").getMetrics();
        assertThat(metrics.getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void aServerErrorAnsweredBeforeTheUploadEndsStillCountsAgainstTheService() {
        PassThroughCircuitBreakerGatewayFilterFactory.Config config =
                new PassThroughCircuitBreakerGatewayFilterFactory.Config("transfers");
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/v1/transfers").body(Flux.never()));

        breakerFilters
                .apply(config)
                .filter(exchange, forwarded -> {
                    forwarded.getRequest().getBody().subscribe();
                    forwarded.getResponse().setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
                    return Mono.empty();
                })
                .block();

        CircuitBreaker.Metrics metrics =
                circuitBreakers.circuitBreaker("transfers").getMetrics();
        assertThat(metrics.getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void aSubmissionSentInFullCountsAgainstTheServiceThatAnswersItTooLate() throws Exception {
        answerAfter(TRANSFERS, Duration.ofMillis(3L * TIMEOUT_MILLIS));
        HttpRequest submission = requestFor("/v1/transfers", TestTokens.valid())
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "00000000-0000-0000-0000-000000000001")
                .POST(HttpRequest.BodyPublishers.ofString("{\"toUserId\":\"u-2\"}"))
                .build();

        for (int call = 0; call < CALLS_THAT_OPEN; call++) {
            assertThat(send(submission).statusCode()).isEqualTo(504);
        }

        assertUnavailable(send(submission), "/v1/transfers");
        assertThat(TRANSFERS.received()).hasSize(CALLS_THAT_OPEN);
    }

    @Test
    void aBreakerWithoutTimeLimiterSettingsIsRefused() {
        PassThroughCircuitBreakerGatewayFilterFactory.Config config =
                new PassThroughCircuitBreakerGatewayFilterFactory.Config("payments");

        assertThatThrownBy(() -> breakerFilters.apply(config))
                .isInstanceOf(ConfigurationNotFoundException.class)
                .hasMessage("Configuration with name 'payments' does not exist");
        assertThat(circuitBreakers.find("payments")).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"ledger", "added-after-startup"})
    @ExtendWith(OutputCaptureExtension.class)
    void aBreakerThatChangesStateIsLoggedAsAWarning(String breaker, CapturedOutput output) {
        // The reset before each test may have logged a change of its own, already captured.
        int writtenBefore = output.getOut().length();

        circuitBreakers.circuitBreaker(breaker).transitionToOpenState();
        if (!"ledger".equals(breaker)) {
            // The other tests read the meters of the route breakers alone.
            circuitBreakers.remove(breaker);
        }

        List<JsonNode> changes = output.getOut()
                .substring(writtenBefore)
                .lines()
                .filter(line -> line.startsWith("{"))
                .map(line -> JsonMapper.builder().build().readTree(line))
                .filter(line -> line.path("message").asString().equals("circuit breaker state changed"))
                .toList();

        assertThat(changes).singleElement().satisfies(line -> {
            assertThat(line.path("level").asString()).isEqualTo("WARN");
            assertThat(line.path("circuit_breaker.name").asString()).isEqualTo(breaker);
            assertThat(line.path("circuit_breaker.state.from").asString()).isEqualTo("CLOSED");
            assertThat(line.path("circuit_breaker.state.to").asString()).isEqualTo("OPEN");
        });
    }

    @Test
    void theStateOfEachBreakerIsScrapedOnTheManagementPort() throws Exception {
        open("ledger", LEDGER, "/v1/wallet");
        HttpRequest scrape = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + managementPort + "/actuator/prometheus"))
                .header(
                        "Authorization",
                        "Basic " + Base64.getEncoder().encodeToString(("scraper:" + SCRAPER_PASSWORD).getBytes()))
                .build();

        List<String> states = send(scrape)
                .body()
                .lines()
                .filter(line -> line.startsWith("resilience4j_circuitbreaker_state{"))
                .filter(line -> line.contains("state=\"open\"") || line.contains("state=\"closed\""))
                .sorted()
                .toList();

        assertThat(states)
                .containsExactly(
                        stateLine("ledger", "closed", "0.0"),
                        stateLine("ledger", "open", "1.0"),
                        stateLine("transfers", "closed", "1.0"),
                        stateLine("transfers", "open", "0.0"));
    }

    private static String stateLine(String breaker, String state, String value) {
        return "resilience4j_circuitbreaker_state{application=\"api-gateway\",group=\"none\",name=\"" + breaker
                + "\",state=\"" + state + "\"} " + value;
    }

    private void open(String breaker, StubService service, String path) throws Exception {
        answerWithStatus(service, 500);
        for (int call = 0; call < CALLS_THAT_OPEN; call++) {
            get(path, TestTokens.valid());
        }
        assertThat(state(breaker)).isEqualTo(CircuitBreaker.State.OPEN);
        service.reset();
    }

    private CircuitBreaker.State state(String breaker) {
        return circuitBreakers.circuitBreaker(breaker).getState();
    }

    private static void answerWithStatus(StubService service, int status) {
        service.answerWith((request, response) -> response.status(status).sendString(Mono.just(SERVICE_ERROR)));
    }

    private static void answerAfter(StubService service, Duration delay) {
        service.answerWith(
                (request, response) -> response.sendString(Mono.just("late").delayElement(delay)));
    }

    private static void assertUnavailable(HttpResponse<String> response, String instance) {
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.headers().allValues("Content-Type")).containsExactly("application/problem+json");
        assertThat(response.headers().allValues("Retry-After")).containsExactly("2");
        assertThat(response.body())
                .isEqualTo("{\"detail\":\"the service is unavailable, retry later\",\"instance\":\"" + instance
                        + "\",\"status\":503,\"title\":\"Service Unavailable\",\"code\":\"SERVICE_UNAVAILABLE\"}");
    }
}
