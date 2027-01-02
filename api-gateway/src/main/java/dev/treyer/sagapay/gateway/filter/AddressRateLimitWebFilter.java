package dev.treyer.sagapay.gateway.filter;

import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetAddress;

/** Refuses the requests of an address that sends too many, before anything is done with them. */
public final class AddressRateLimitWebFilter implements WebFilter {

    private static final String TOO_MANY_REQUESTS_DETAIL = "too many requests from this address, retry later";
    private static final String ACTUATOR_SERVER_NAMESPACE = WebServerNamespace.MANAGEMENT.getValue();

    private final ClientAddressResolver clientAddressResolver;
    private final AddressRateLimiter rateLimiter;
    private final RefusedAddressLog refusedAddressLog;
    private final JsonMapper jsonMapper;

    public AddressRateLimitWebFilter(
            ClientAddressResolver clientAddressResolver,
            AddressRateLimiter rateLimiter,
            RefusedAddressLog refusedAddressLog,
            JsonMapper jsonMapper) {
        this.clientAddressResolver = clientAddressResolver;
        this.rateLimiter = rateLimiter;
        this.refusedAddressLog = refusedAddressLog;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        // The management port answers the unexposed paths through the chain of the application port.
        if (WebServerApplicationContext.hasServerNamespace(
                exchange.getApplicationContext(), ACTUATOR_SERVER_NAMESPACE)) {
            return chain.filter(exchange);
        }
        InetAddress clientAddress = clientAddressResolver.getClientAddress(exchange.getRequest());
        AddressRateLimiter.Admission admission = rateLimiter.tryAdmit(clientAddress);
        if (admission.isAdmitted()) {
            return chain.filter(exchange);
        }
        refusedAddressLog.recordRefusal(clientAddress);
        return ProblemResponses.writeRetryableProblem(
                exchange,
                jsonMapper,
                HttpStatus.TOO_MANY_REQUESTS,
                AppErrorCode.TOO_MANY_REQUESTS,
                TOO_MANY_REQUESTS_DETAIL,
                admission.retryDelay());
    }
}
