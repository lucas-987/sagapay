package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.FaultProxy;
import dev.treyer.sagapay.gateway.support.TestRedis;
import io.lettuce.core.ClientOptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class UserRateLimitStartTest extends GatewayTestBase {

    private static final FaultProxy REDIS = FaultProxy.before(TestRedis.host(), TestRedis.port());

    @DynamicPropertySource
    static void redisOfTheGateway(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", REDIS::port);
    }

    @Autowired
    private LettuceConnectionFactory connectionFactory;

    /** A Redis that is away or hangs must not make the gateway keep every command sent to it. */
    @Test
    void theCommandsWaitingForRedisAreBoundedAndRefusedWhileItIsDisconnected() {
        ClientOptions options =
                connectionFactory.getClientConfiguration().getClientOptions().orElseThrow();

        assertThat(options.getRequestQueueSize()).isEqualTo(1000);
        assertThat(options.getDisconnectedBehavior()).isEqualTo(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
    }

    /** Otherwise the first request pays for the connection, and passes uncounted if that is slow. */
    @Test
    void theConnectionToRedisIsOpenedWhenTheGatewayStartsAndNotByTheFirstRequest() {
        await().atMost(Duration.ofSeconds(5)).until(() -> REDIS.countOpenedConnections() > 0);
    }
}
