package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.TestIdentityProvider;
import dev.treyer.sagapay.gateway.support.TestRedis;
import dev.treyer.sagapay.gateway.support.TestTokens;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.client.ReactorResourceFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * The limit of each user on a real Redis, with the default limits. Redis counts in whole seconds of
 * its own clock: a test starts its requests as a second begins. Each test has users of its own.
 */
// A slow answer of a loaded machine must not let a request pass uncounted: the deadline is not what
// these tests are about.
@TestPropertySource(
        properties = {
            "gateway.address-limit.exempt-addresses=127.0.0.0/8,::1",
            "gateway.user-limit.timeout=" + UserRateLimitTest.GENEROUS_TIMEOUT
        })
class UserRateLimitTest extends GatewayTestBase {

    static final String GENEROUS_TIMEOUT = "5s";

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    /** Closing an instance would otherwise stop the event loops that the whole JVM shares. */
    @TestConfiguration(proxyBeanMethods = false)
    static class OwnEventLoops {

        @Bean
        ReactorResourceFactory reactorResourceFactory() {
            ReactorResourceFactory resources = new ReactorResourceFactory();
            resources.setUseGlobalResources(false);
            return resources;
        }
    }

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Autowired
    private MeterRegistry meters;

    @DynamicPropertySource
    static void redisOfTheGateway(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", TestRedis::host);
        registry.add("spring.data.redis.port", TestRedis::port);
    }

    private static String newUser() {
        return TestTokens.ofUser(UUID.randomUUID().toString());
    }

    @BeforeEach
    void warmUp() {
        // The first requests of a context read the key set and load the script, which takes a while.
        send(port, "GET", "/v1/wallet", newUser());
        send(port, "POST", "/v1/transfers", newUser());
        resetStubs();
    }

    private static HttpResponse<String> send(int gatewayPort, String method, String path, String token) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + gatewayPort + path))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .header("Authorization", "Bearer " + token)
                .build();
        try {
            return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Integer> statuses(String method, String path, String token, int requests) {
        return IntStream.range(0, requests)
                .mapToObj(number -> send(port, method, path, token).statusCode())
                .toList();
    }

    private long redisSecond() {
        return redis.execute(connection -> connection.serverCommands().time(TimeUnit.SECONDS))
                .blockFirst();
    }

    private void awaitTheNextRedisSecond() {
        long second = redisSecond();
        await().pollInterval(Duration.ofMillis(5)).until(() -> redisSecond() > second);
    }

    private static List<Integer> accepted(int count, int refused) {
        return Stream.concat(
                        IntStream.range(0, count).mapToObj(number -> 200),
                        IntStream.range(0, refused).mapToObj(number -> 429))
                .toList();
    }

    @ParameterizedTest(name = "{0} {1}: {2} at once, then {3} a second")
    @CsvSource({"POST, /v1/transfers, 10, 5", "GET, /v1/wallet, 40, 20"})
    void theBurstIsAcceptedAndAfterItOnlyTheSustainedRate(String method, String path, int burst, int perSecond) {
        String user = newUser();
        awaitTheNextRedisSecond();

        assertThat(statuses(method, path, user, burst + 1)).isEqualTo(accepted(burst, 1));

        awaitTheNextRedisSecond();
        assertThat(statuses(method, path, user, perSecond + 1)).isEqualTo(accepted(perSecond, 1));
    }

    @Test
    void aRefusedRequestReceivesTheProblemWithRetryAfterAndReachesNoService() {
        String user = newUser();
        awaitTheNextRedisSecond();
        statuses("POST", "/v1/transfers", user, 10);
        TRANSFERS.reset();

        HttpResponse<String> response = send(port, "POST", "/v1/transfers", user);

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().allValues("Content-Type")).containsExactly("application/problem+json");
        assertThat(response.headers().allValues("Retry-After")).containsExactly("1");
        assertThat(response.body())
                .isEqualTo("{\"detail\":\"too many requests from this user, retry later\","
                        + "\"instance\":\"/v1/transfers\",\"status\":429,\"title\":\"Too Many Requests\","
                        + "\"code\":\"TOO_MANY_REQUESTS\"}");
        assertThat(TRANSFERS.received()).isEmpty();
    }

    @ParameterizedTest(name = "{0} {1} is not sending money")
    @CsvSource({
        "GET, /v1/wallet",
        "GET, /v1/transfers",
        "POST, /v1/transfers/0b0e6f57-51c4-4f0e-9a8e-3c1f4f1f2a3b:confirm"
    })
    void aUserWhoSendsMoneyTooOftenCanStillDoEverythingElse(String method, String path) {
        String user = newUser();
        awaitTheNextRedisSecond();
        assertThat(statuses("POST", "/v1/transfers", user, 11)).isEqualTo(accepted(10, 1));

        assertThat(send(port, method, path, user).statusCode()).isEqualTo(200);
    }

    @Test
    void anEncodedSpellingOfTheTransferPathIsStillSendingMoney() {
        String user = newUser();
        awaitTheNextRedisSecond();
        statuses("POST", "/v1/transfers", user, 10);

        assertThat(send(port, "POST", "/v1/%74ransfers", user).statusCode()).isEqualTo(429);
    }

    @Test
    void aRequestThatRedisCountsIsNotReportedAsUncounted() {
        double before = meters.get("ratelimit.check.skipped").counter().count();

        assertThat(statuses("POST", "/v1/transfers", newUser(), 20)).contains(200, 429);

        assertThat(meters.get("ratelimit.check.skipped").counter().count()).isEqualTo(before);
    }

    @Test
    void anotherUserIsNotAffected() {
        String user = newUser();
        awaitTheNextRedisSecond();
        statuses("POST", "/v1/transfers", user, 11);

        assertThat(send(port, "POST", "/v1/transfers", newUser()).statusCode()).isEqualTo(200);
    }

    @Test
    void theTokensOfOneUserShareItsCounters() {
        String subject = UUID.randomUUID().toString();
        awaitTheNextRedisSecond();
        String first = TestTokens.ofUser(subject);
        String second = TestTokens.ofUser(subject);
        assertThat(second).isNotEqualTo(first);
        statuses("POST", "/v1/transfers", first, 10);

        assertThat(send(port, "POST", "/v1/transfers", second).statusCode()).isEqualTo(429);
    }

    @Test
    void verifiedTokensWithoutASubjectShareOneCounter() {
        List<String> tokens = IntStream.range(0, 11)
                .mapToObj(number -> TestTokens.withoutSubject())
                .toList();
        assertThat(tokens).doesNotHaveDuplicates();
        awaitTheNextRedisSecond();

        assertThat(tokens.stream()
                        .map(token -> send(port, "POST", "/v1/transfers", token).statusCode())
                        .toList())
                .isEqualTo(accepted(10, 1));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"POST, /v1/transfers, money-sending", "GET, /v1/wallet, other-requests"})
    void theCountersOfAUserAreTwoKeysThatExpireAfterTwiceTheTimeOfAFullRefill(
            String method, String path, String limit) {
        String subject = UUID.randomUUID().toString();

        send(port, method, path, TestTokens.ofUser(subject));

        String prefix = "request_rate_limiter.{" + limit + "." + subject + "}.";
        assertThat(redis.keys("*" + subject + "*").collectList().block())
                .containsExactlyInAnyOrder(prefix + "tokens", prefix + "timestamp");
        assertThat(Flux.just(prefix + "tokens", prefix + "timestamp")
                        .concatMap(redis::getExpire)
                        .collectList()
                        .block())
                .allSatisfy(lifetime -> assertThat(lifetime).isBetween(Duration.ofSeconds(3), Duration.ofSeconds(4)))
                .hasSize(2);
    }

    private static ConfigurableApplicationContext startInstance(String... settings) {
        Stream<String> wiring = Stream.of(
                "--server.port=0",
                "--ORCHESTRATOR_URI=" + TRANSFERS.uri(),
                "--spring.security.oauth2.resourceserver.jwt.issuer-uri=" + TestTokens.ISSUER,
                "--spring.security.oauth2.resourceserver.jwt.jwk-set-uri=" + TestIdentityProvider.jwkSetUri(),
                "--spring.data.redis.host=" + TestRedis.host(),
                "--spring.data.redis.port=" + TestRedis.port(),
                "--gateway.user-limit.timeout=" + GENEROUS_TIMEOUT);
        return new SpringApplicationBuilder(ApiGatewayApplication.class, OwnEventLoops.class)
                .run(Stream.concat(wiring, Stream.of(settings)).toArray(String[]::new));
    }

    private static int portOf(ConfigurableApplicationContext instance) {
        return Integer.parseInt(instance.getEnvironment().getProperty("local.server.port"));
    }

    @Test
    void aBurstEqualToTheRateIsTheLimitOfAnInstanceThatStartsWithIt() {
        try (ConfigurableApplicationContext other = startInstance("--gateway.user-limit.money-sending.burst=5")) {
            int otherPort = portOf(other);
            send(otherPort, "POST", "/v1/transfers", newUser());
            String user = newUser();
            awaitTheNextRedisSecond();

            assertThat(IntStream.range(0, 6)
                            .mapToObj(number -> send(otherPort, "POST", "/v1/transfers", user)
                                    .statusCode())
                            .toList())
                    .isEqualTo(accepted(5, 1));
        }
    }

    @Test
    void aBurstBelowTheRateFailsTheStartAndNamesTheSetting() {
        assertThatThrownBy(() -> startInstance("--gateway.user-limit.money-sending.burst=4"))
                .rootCause()
                .hasMessage("gateway.user-limit.money-sending.burst must be at least requests-per-second");
    }

    @Test
    void transfersSentAtOnceThroughTwoInstancesDoNotExceedTheBurst() {
        try (ConfigurableApplicationContext other = startInstance()) {
            int otherPort = portOf(other);
            send(otherPort, "POST", "/v1/transfers", newUser());
            String user = newUser();
            awaitTheNextRedisSecond();

            List<CompletableFuture<Integer>> calls = IntStream.range(0, 11)
                    .mapToObj(number -> CLIENT.sendAsync(
                                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                                                    + (number % 2 == 0 ? port : otherPort) + "/v1/transfers"))
                                            .POST(HttpRequest.BodyPublishers.noBody())
                                            .header("Authorization", "Bearer " + user)
                                            .build(),
                                    HttpResponse.BodyHandlers.discarding())
                            .thenApply(HttpResponse::statusCode))
                    .toList();

            assertThat(calls.stream().map(CompletableFuture::join).toList())
                    .containsExactlyInAnyOrderElementsOf(accepted(10, 1));
        }
    }

    @Test
    void twoInstancesOfTheGatewayShareTheCounters() {
        try (ConfigurableApplicationContext other = startInstance()) {
            int otherPort = portOf(other);
            send(otherPort, "POST", "/v1/transfers", newUser());
            String user = newUser();
            awaitTheNextRedisSecond();

            List<Integer> statuses = IntStream.range(0, 11)
                    .mapToObj(number -> send(number % 2 == 0 ? port : otherPort, "POST", "/v1/transfers", user)
                            .statusCode())
                    .toList();

            assertThat(statuses).isEqualTo(accepted(10, 1));
            assertThat(send(otherPort, "POST", "/v1/transfers", user).statusCode())
                    .isEqualTo(429);
        }
    }

    @Test
    void openingTheActivityStreamCountsAsOneRequestAndTheOpenStreamIsNeverInterrupted() throws Exception {
        Sinks.Many<String> laterEvents = Sinks.many().unicast().onBackpressureBuffer();
        TRANSFERS.answerWith((request, response) -> Mono.from(response.header("Content-Type", "text/event-stream")
                .sendString(Flux.concat(Mono.just("data: first\n\n"), laterEvents.asFlux()))));
        String user = newUser();
        BlockingQueue<String> received = new LinkedBlockingQueue<>();
        awaitTheNextRedisSecond();

        CompletableFuture<Void> reading = CLIENT.sendAsync(
                        requestFor("/v1/activity:stream", user).GET().build(), HttpResponse.BodyHandlers.ofLines())
                .thenAccept(response ->
                        response.body().filter(line -> !line.isEmpty()).forEach(received::add));
        assertThat(received.poll(10, TimeUnit.SECONDS)).isEqualTo("data: first");

        assertThat(statuses("GET", "/v1/wallet", user, 40)).isEqualTo(accepted(39, 1));

        laterEvents.tryEmitNext("data: second\n\n");
        assertThat(received.poll(5, TimeUnit.SECONDS)).isEqualTo("data: second");
        assertThat(reading).isNotDone();
        laterEvents.tryEmitComplete();
        reading.get(5, TimeUnit.SECONDS);
    }
}
