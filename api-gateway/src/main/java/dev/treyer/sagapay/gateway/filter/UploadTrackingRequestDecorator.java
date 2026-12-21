package dev.treyer.sagapay.gateway.filter;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import reactor.core.publisher.Flux;

/** A request whose body has been asked of the client and has not all arrived. */
final class UploadTrackingRequestDecorator extends ServerHttpRequestDecorator {

    private volatile boolean awaitingClient;

    UploadTrackingRequestDecorator(ServerHttpRequest request) {
        super(request);
    }

    @Override
    public Flux<DataBuffer> getBody() {
        return super.getBody()
                .doOnSubscribe(subscription -> awaitingClient = true)
                .doOnComplete(() -> awaitingClient = false);
    }

    boolean isAwaitingRequestBody() {
        return awaitingClient;
    }
}
