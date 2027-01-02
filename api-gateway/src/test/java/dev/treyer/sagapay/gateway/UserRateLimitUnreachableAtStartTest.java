package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.FaultProxy;
import dev.treyer.sagapay.gateway.support.TestRedis;
import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** A Redis that has never answered: every request has to try to connect to it. */
@TestPropertySource(properties = "gateway.address-limit.exempt-addresses=127.0.0.0/8,::1")
class UserRateLimitUnreachableAtStartTest extends GatewayTestBase {

    private static final FaultProxy REDIS = FaultProxy.before(TestRedis.host(), TestRedis.port());

    static {
        REDIS.stall();
    }

    @DynamicPropertySource
    static void redisOfTheGateway(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", REDIS::port);
    }

    @Test
    void concurrentRequestsDoNotWaitForOneAnother() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = requestFor("/v1/wallet", TestTokens.valid()).GET().build();
        // Reads the key set, so that only Redis is left to wait for.
        client.send(request, HttpResponse.BodyHandlers.discarding());

        long start = System.nanoTime();
        List<CompletableFuture<Integer>> calls = IntStream.range(0, 30)
                .mapToObj(number -> client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                        .thenApply(HttpResponse::statusCode))
                .toList();
        List<Integer> statuses = calls.stream().map(CompletableFuture::join).toList();

        assertThat(statuses).hasSize(30).containsOnly(200);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
    }
}
