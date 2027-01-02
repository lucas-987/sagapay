package dev.treyer.sagapay.gateway.config;

import dev.treyer.sagapay.gateway.filter.FailureReportingRedisTemplate;
import dev.treyer.sagapay.gateway.filter.UserLimitAvailability;
import dev.treyer.sagapay.gateway.filter.UserRateLimitWebFilter;
import io.lettuce.core.ClientOptions;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.ReactiveRedisConnection;
import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/** The limit of each user, whose counters are in Redis. */
@Configuration
@EnableConfigurationProperties(UserRateLimitProperties.class)
class UserRateLimitRedisConfig {

    // Far above what is in flight while Redis answers within the deadline of a request.
    private static final int MAX_QUEUED_REDIS_COMMANDS = 1000;

    private final UserRateLimitProperties userLimit;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ReactiveRedisConnectionFactory connectionFactory;
    private final RedisScript<List<Long>> redisRequestRateLimiterScript;
    private final ConfigurationService configurationService;

    UserRateLimitRedisConfig(
            UserRateLimitProperties userLimit,
            ReactiveStringRedisTemplate redisTemplate,
            ReactiveRedisConnectionFactory connectionFactory,
            RedisScript<List<Long>> redisRequestRateLimiterScript,
            ConfigurationService configurationService) {
        this.userLimit = userLimit;
        this.redisTemplate = redisTemplate;
        this.connectionFactory = connectionFactory;
        this.redisRequestRateLimiterScript = redisRequestRateLimiterScript;
        this.configurationService = configurationService;
    }

    /** Not a bean: as one, it would filter every request, outside the security chain too. */
    UserRateLimitWebFilter newUserRateLimitFilter(JsonMapper jsonMapper, UserLimitAvailability availability) {
        return new UserRateLimitWebFilter(
                new RedisRateLimiter(
                        new FailureReportingRedisTemplate(connectionFactory),
                        redisRequestRateLimiterScript,
                        configurationService),
                configOf(userLimit.moneySending()),
                configOf(userLimit.otherRequests()),
                userLimit.timeout(),
                jsonMapper,
                availability);
    }

    /**
     * A command that times out stays queued until Redis answers or is connected again: unbounded, a
     * long outage would fill the memory of the gateway. Static, since the connection factory that this
     * class needs is built with it.
     */
    @Bean
    static LettuceClientOptionsBuilderCustomizer redisCommandQueueBound() {
        return options -> options.requestQueueSize(MAX_QUEUED_REDIS_COMMANDS)
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
    }

    /**
     * Opens the connection to Redis when the gateway starts: opening it can outlast the deadline of a
     * request, which would then pass uncounted and raise the alert after every restart.
     */
    @Bean
    ApplicationRunner redisConnectionOpener() {
        // A Redis that is away must not fail the start: the first request reports it.
        return arguments -> redisTemplate
                .execute(ReactiveRedisConnection::ping)
                .onErrorComplete()
                .blockLast();
    }

    private static RedisRateLimiter.Config configOf(UserRateLimitProperties.Limit limit) {
        return new RedisRateLimiter.Config()
                .setReplenishRate(limit.requestsPerSecond())
                .setBurstCapacity(limit.burst());
    }
}
