package dev.treyer.sagapay.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeySetReadLimitFilterTest {

    private static final URI KEY_SET = URI.create("http://keycloak.test/certs");

    private final AtomicLong nanoTime = new AtomicLong(-5_000_000_000L);
    // Long for the tests that hold a call open: a stall of the machine must not time it out.
    private final KeySetReadLimitFilter filter = filterWithReadTimeout(Duration.ofSeconds(30));
    private final List<URI> calls = new ArrayList<>();

    private record Read(int status, String etag, String body) {}

    private KeySetReadLimitFilter filterWithReadTimeout(Duration readTimeout) {
        return new KeySetReadLimitFilter(Duration.ofSeconds(10), readTimeout, nanoTime::get);
    }

    private Mono<Read> read(URI url, ExchangeFunction keycloak) {
        return read(filter, url, keycloak);
    }

    private Mono<Read> read(KeySetReadLimitFilter limit, URI url, ExchangeFunction keycloak) {
        ExchangeFunction recorded = request -> Mono.defer(() -> {
            calls.add(request.url());
            return keycloak.exchange(request);
        });
        return limit.filter(ClientRequest.create(HttpMethod.GET, url).build(), recorded)
                .flatMap(response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(body -> new Read(
                                response.statusCode().value(),
                                response.headers().asHttpHeaders().getFirst("ETag"),
                                body)));
    }

    // As a signal: a blocking read that gives up by itself fails with a TimeoutException too.
    private static Throwable failureOf(Mono<Read> read) {
        return read.materialize().block(Duration.ofSeconds(5)).getThrowable();
    }

    private static ExchangeFunction answering(HttpStatus status, String body) {
        return request -> Mono.just(ClientResponse.create(status)
                .header("ETag", body + "-tag")
                .body(body)
                .build());
    }

    @Test
    void withinTheIntervalTheLastAnswerIsGivenAgainWithoutACall() {
        read(KEY_SET, answering(HttpStatus.OK, "first")).block();
        nanoTime.addAndGet(Duration.ofSeconds(10).toNanos() - 1);

        Read again = read(KEY_SET, answering(HttpStatus.OK, "second")).block();

        assertThat(again).isEqualTo(new Read(200, "first-tag", "first"));
        assertThat(calls).containsExactly(KEY_SET);
    }

    @Test
    void onceTheIntervalHasPassedTheKeySetIsReadAgain() {
        read(KEY_SET, answering(HttpStatus.OK, "first")).block();
        nanoTime.addAndGet(Duration.ofSeconds(10).toNanos());

        Read again = read(KEY_SET, answering(HttpStatus.OK, "second")).block();

        assertThat(again).isEqualTo(new Read(200, "second-tag", "second"));
        assertThat(calls).containsExactly(KEY_SET, KEY_SET);
    }

    @Test
    void anErrorStatusIsNotAskedForAgainWithinTheInterval() {
        read(KEY_SET, answering(HttpStatus.SERVICE_UNAVAILABLE, "")).block();

        Read again = read(KEY_SET, answering(HttpStatus.OK, "second")).block();

        assertThat(again).isEqualTo(new Read(503, "-tag", ""));
        assertThat(calls).containsExactly(KEY_SET);
    }

    @Test
    void aCallThatFailsIsNotRepeatedWithinTheInterval() {
        ExchangeFunction unreachable = request -> Mono.error(new IllegalStateException("unreachable"));
        assertThatThrownBy(() -> read(KEY_SET, unreachable).block()).hasMessage("unreachable");

        assertThatThrownBy(
                        () -> read(KEY_SET, answering(HttpStatus.OK, "second")).block())
                .hasMessage("unreachable");
        assertThat(calls).containsExactly(KEY_SET);

        nanoTime.addAndGet(Duration.ofSeconds(10).toNanos());
        assertThat(read(KEY_SET, answering(HttpStatus.OK, "second")).block())
                .isEqualTo(new Read(200, "second-tag", "second"));
    }

    @Test
    void requestsMadeWhileACallIsUnderWayShareIt() {
        Sinks.One<ClientResponse> answer = Sinks.one();
        List<Read> reads = new ArrayList<>();
        read(KEY_SET, request -> answer.asMono()).subscribe(reads::add);
        read(KEY_SET, request -> answer.asMono()).subscribe(reads::add);

        answer.tryEmitValue(ClientResponse.create(HttpStatus.OK).body("keys").build());

        assertThat(reads).containsExactly(new Read(200, null, "keys"), new Read(200, null, "keys"));
        assertThat(calls).containsExactly(KEY_SET);
    }

    @Test
    void aCallWithoutAnAnswerInTimeIsCancelledAndItsFailureGivenAgain() {
        AtomicBoolean isCancelled = new AtomicBoolean();
        ExchangeFunction silent = request -> Mono.<ClientResponse>never().doOnCancel(() -> isCancelled.set(true));

        KeySetReadLimitFilter impatient = filterWithReadTimeout(Duration.ofMillis(100));

        assertThat(failureOf(read(impatient, KEY_SET, silent))).isInstanceOf(TimeoutException.class);

        assertThat(isCancelled).isTrue();
        assertThat(failureOf(read(impatient, KEY_SET, answering(HttpStatus.OK, "second"))))
                .isInstanceOf(TimeoutException.class);
        assertThat(calls).containsExactly(KEY_SET);
    }

    @Test
    void aCallWhoseAnswerStopsHalfwayFailsInTime() {
        ExchangeFunction stalled = request -> Mono.just(
                ClientResponse.create(HttpStatus.OK).body(Flux.never()).build());

        KeySetReadLimitFilter impatient = filterWithReadTimeout(Duration.ofMillis(100));

        assertThat(failureOf(read(impatient, KEY_SET, stalled))).isInstanceOf(TimeoutException.class);
    }

    @Test
    void eachAddressHasItsOwnInterval() {
        URI metadata = URI.create("http://keycloak.test/.well-known/openid-configuration");
        read(metadata, answering(HttpStatus.OK, "metadata")).block();

        Read keys = read(KEY_SET, answering(HttpStatus.OK, "keys")).block();

        assertThat(keys).isEqualTo(new Read(200, "keys-tag", "keys"));
        assertThat(calls).containsExactly(metadata, KEY_SET);
    }
}
