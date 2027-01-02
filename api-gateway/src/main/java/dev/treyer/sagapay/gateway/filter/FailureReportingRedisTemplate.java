package dev.treyer.sagapay.gateway.filter;

import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A template that keeps why a script failed. The rate limiter swallows the error and only says that
 * it could not count: a caller that puts a holder in the context of its request finds the cause there.
 */
public final class FailureReportingRedisTemplate extends ReactiveStringRedisTemplate {

    static final Class<FailureReportingRedisTemplate> FAILURE_HOLDER = FailureReportingRedisTemplate.class;

    public FailureReportingRedisTemplate(ReactiveRedisConnectionFactory connectionFactory) {
        super(connectionFactory);
    }

    @Override
    public <T> Flux<T> execute(RedisScript<T> script, List<String> keys, List<?> args) {
        return Flux.deferContextual(context -> super.execute(script, keys, args)
                .doOnError(failure -> context.<AtomicReference<Throwable>>getOrEmpty(FAILURE_HOLDER)
                        .ifPresent(holder -> holder.set(failure))));
    }
}
