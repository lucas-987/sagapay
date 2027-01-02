package dev.treyer.sagapay.gateway.filter;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Calls the identity provider at most once per interval and address. The decoder reads the key set
 * again for every token that names a key it does not hold, so anyone could otherwise make it call as
 * often as they send tokens. Within the interval the last outcome is given again, a failure included.
 * A call that gets no whole answer in time fails: the requests that share it have no other bound,
 * since the routes time a request only once its token is verified.
 */
public final class KeySetReadLimitFilter implements ExchangeFilterFunction {

    private final long minReadIntervalNanos;
    private final Duration readTimeout;
    private final LongSupplier nanoTime;
    private final Map<URI, Read> lastReads = new ConcurrentHashMap<>();

    public KeySetReadLimitFilter(Duration minReadInterval, Duration readTimeout, LongSupplier nanoTime) {
        this.minReadIntervalNanos = minReadInterval.toNanos();
        this.readTimeout = readTimeout;
        this.nanoTime = nanoTime;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return Mono.defer(() -> {
            long now = nanoTime.getAsLong();
            Read read = lastReads.compute(
                    request.url(),
                    (url, last) -> last != null && now - last.startedNanos() < minReadIntervalNanos
                            ? last
                            // Cached, so that the requests made while it is under way share it.
                            : new Read(
                                    now,
                                    next.exchange(request)
                                            .flatMap(Answer::read)
                                            .timeout(readTimeout)
                                            .cache()));
            return read.answer().map(Answer::toResponse);
        });
    }

    private record Read(long startedNanos, Mono<Answer> answer) {}

    /** A response read whole, which can be handed out any number of times. */
    private record Answer(HttpStatusCode status, HttpHeaders headers, String body) {

        static Mono<Answer> read(ClientResponse response) {
            return response.bodyToMono(String.class)
                    .defaultIfEmpty("")
                    .map(body ->
                            new Answer(response.statusCode(), response.headers().asHttpHeaders(), body));
        }

        ClientResponse toResponse() {
            return ClientResponse.create(status)
                    .headers(copy -> copy.addAll(headers))
                    .body(body)
                    .build();
        }
    }
}
