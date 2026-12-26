package dev.treyer.sagapay.gateway.filter;

import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.util.matcher.InetAddressMatcher;
import org.springframework.security.util.matcher.InetAddressMatchers;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;

/**
 * The address a request comes from. Each proxy appends the address it received the request from to
 * X-Forwarded-For, so the header is read from its end, and only as far as trusted proxies wrote it:
 * whatever stands before may have been written by the client.
 */
public final class ClientAddressResolver {

    private static final String FORWARDED_FOR_HEADER = "X-Forwarded-For";
    private static final InetAddress UNKNOWN_PEER = InetAddress.ofLiteral("0.0.0.0");

    private final List<InetAddressMatcher> trustedProxies;

    public ClientAddressResolver(List<String> trustedProxies) {
        this.trustedProxies =
                trustedProxies.stream().map(InetAddressMatchers::fromIpAddress).toList();
    }

    InetAddress getClientAddress(ServerHttpRequest request) {
        InetSocketAddress peer = request.getRemoteAddress();
        InetAddress client = peer == null ? UNKNOWN_PEER : peer.getAddress();
        List<String> entries = request.getHeaders().getOrEmpty(FORWARDED_FOR_HEADER).stream()
                // A negative limit keeps the empty entries, which end the chain like any other non-address.
                .flatMap(line -> Arrays.stream(line.split(",", -1)))
                .toList();
        for (String entry : entries.reversed()) {
            if (!isTrustedProxy(client)) {
                return client;
            }
            try {
                client = InetAddress.ofLiteral(entry.strip());
            } catch (IllegalArgumentException notAnAddress) {
                // No proxy of the system writes such an entry: the last address read is the answer.
                return client;
            }
        }
        return client;
    }

    private boolean isTrustedProxy(InetAddress address) {
        return trustedProxies.stream().anyMatch(proxy -> proxy.matches(address));
    }
}
