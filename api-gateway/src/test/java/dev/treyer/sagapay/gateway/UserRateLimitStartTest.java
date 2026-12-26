package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.FaultProxy;
import dev.treyer.sagapay.gateway.support.TestRedis;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;

import static org.awaitility.Awaitility.await;

class UserRateLimitStartTest extends GatewayTestBase {

    private static final FaultProxy REDIS = FaultProxy.before(TestRedis.host(), TestRedis.port());

    @DynamicPropertySource
    static void redisOfTheGateway(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", REDIS::port);
    }

    /** Otherwise the first request pays for the connection, and passes uncounted if that is slow. */
    @Test
    void theConnectionToRedisIsOpenedWhenTheGatewayStartsAndNotByTheFirstRequest() {
        await().atMost(Duration.ofSeconds(5)).until(() -> REDIS.countOpenedConnections() > 0);
    }
}
