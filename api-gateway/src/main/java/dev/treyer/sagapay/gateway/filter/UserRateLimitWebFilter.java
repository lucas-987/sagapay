package dev.treyer.sagapay.gateway.filter;

import org.jspecify.annotations.Nullable;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Refuses the requests of a user who sends too many, once the token is verified. The counters are in
 * Redis, shared by every instance. A request that cannot be counted is accepted.
 */
public final class UserRateLimitWebFilter implements WebFilter {

    private static final String TOO_MANY_REQUESTS_DETAIL = "too many requests from this user, retry later";
    private static final String MONEY_SENDING_LIMIT = "money-sending";
    private static final String OTHER_REQUESTS_LIMIT = "other-requests";
    // The counters refill once a second.
    private static final Duration LIMITER_REFILL_PERIOD = Duration.ofSeconds(1);
    // What the rate limiter gives as the remaining requests when Redis did not answer: it accepts the
    // request and raises no error.
    private static final String UNKNOWN_REMAINING_REQUESTS = "-1";

    private static final RateLimiter.Response UNCOUNTED_ANSWER =
            new RateLimiter.Response(true, Map.of(RedisRateLimiter.REMAINING_HEADER, UNKNOWN_REMAINING_REQUESTS));

    // Matched as the routes match paths, so that no spelling of the path escapes its limit.
    private static final ServerWebExchangeMatcher MONEY_SENDING_MATCHER =
            ServerWebExchangeMatchers.pathMatchers(HttpMethod.POST, "/v1/transfers");

    private final RedisRateLimiter rateLimiter;
    private final JsonMapper jsonMapper;
    private final UserLimitAvailability availability;
    private final Duration timeout;

    public UserRateLimitWebFilter(
            RedisRateLimiter rateLimiter,
            RedisRateLimiter.Config moneySendingLimit,
            RedisRateLimiter.Config otherRequestsLimit,
            Duration timeout,
            JsonMapper jsonMapper,
            UserLimitAvailability availability) {
        this.timeout = timeout;
        this.availability = availability;
        this.rateLimiter = rateLimiter;
        this.jsonMapper = jsonMapper;
        rateLimiter.getConfig().put(MONEY_SENDING_LIMIT, moneySendingLimit);
        rateLimiter.getConfig().put(OTHER_REQUESTS_LIMIT, otherRequestsLimit);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return exchange.getPrincipal()
                .cast(JwtAuthenticationToken.class)
                // Verified tokens that name no user share one counter rather than having no limit.
                .map(token -> Objects.toString(token.getToken().getSubject(), ""))
                .flatMap(user -> MONEY_SENDING_MATCHER
                        .matches(exchange)
                        .flatMap(match ->
                                countRequest(match.isMatch() ? MONEY_SENDING_LIMIT : OTHER_REQUESTS_LIMIT, user)))
                .flatMap(answer -> answer.isAllowed()
                        ? chain.filter(exchange)
                        : ProblemResponses.writeRetryableProblem(
                                exchange,
                                jsonMapper,
                                HttpStatus.TOO_MANY_REQUESTS,
                                AppErrorCode.TOO_MANY_REQUESTS,
                                TOO_MANY_REQUESTS_DETAIL,
                                LIMITER_REFILL_PERIOD));
    }

    private Mono<RateLimiter.Response> countRequest(String limit, String user) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        // The shared connection to Redis is opened by the thread that first needs it, under a lock:
        // while Redis hangs, requests would otherwise wait for one another on the event loop.
        return rateLimiter
                .isAllowed(limit, user)
                .contextWrite(context -> context.put(FailureReportingRedisTemplate.FAILURE_HOLDER, failure))
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(timeout)
                .onErrorResume(TimeoutException.class, deadline -> {
                    failure.set(deadline);
                    return Mono.just(UNCOUNTED_ANSWER);
                })
                .doOnNext(answer -> recordAnswer(answer, failure.get()));
    }

    private void recordAnswer(RateLimiter.Response answer, @Nullable Throwable failure) {
        availability.recordRequest(
                !UNKNOWN_REMAINING_REQUESTS.equals(answer.getHeaders().get(RedisRateLimiter.REMAINING_HEADER)),
                failure);
    }
}
