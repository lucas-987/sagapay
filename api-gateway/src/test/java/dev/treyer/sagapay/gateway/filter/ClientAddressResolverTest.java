package dev.treyer.sagapay.gateway.filter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClientAddressResolverTest {

    private static final String PROXY = "10.0.0.1";

    private final ClientAddressResolver resolver = new ClientAddressResolver(List.of("10.0.0.0/8", "fd00::/8"));

    private static MockServerHttpRequest.BaseBuilder<?> requestFrom(String peer) {
        return MockServerHttpRequest.get("/v1/wallet")
                .remoteAddress(new InetSocketAddress(InetAddress.ofLiteral(peer), 50000));
    }

    @ParameterizedTest(name = "peer {0}, X-Forwarded-For [{1}]: client {2}")
    @CsvSource(
            delimiter = '|',
            value = {
                // A peer that is no trusted proxy is the client, whatever it claims.
                "203.0.113.9|198.51.100.1|203.0.113.9",
                "203.0.113.9|198.51.100.1, 10.0.0.2|203.0.113.9",
                // One entry, added by the trusted proxy.
                "10.0.0.1|198.51.100.1|198.51.100.1",
                // Several entries: the nearest one that is not a trusted proxy.
                "10.0.0.1|192.0.2.66, 198.51.100.1|198.51.100.1",
                "10.0.0.1|192.0.2.66,198.51.100.1 , 10.0.0.2|198.51.100.1",
                // Only proxies: the farthest of them.
                "10.0.0.1|10.0.0.3, 10.0.0.2|10.0.0.3",
                // What a proxy cannot have written ends the chain.
                "10.0.0.1|198.51.100.1, unknown|10.0.0.1",
                "10.0.0.1|198.51.100.1, unknown, 10.0.0.2|10.0.0.2",
                "10.0.0.1|proxy.example.org|10.0.0.1",
                "10.0.0.1|''|10.0.0.1",
                "10.0.0.1|198.51.100.1,|10.0.0.1",
                "fd00::1|2001:db8::7|2001:db8:0:0:0:0:0:7"
            })
    void readsTheForwardingHeaderOnlyAsFarAsTrustedProxiesWroteIt(String peer, String header, String client) {
        MockServerHttpRequest request =
                requestFrom(peer).header("X-Forwarded-For", header).build();

        assertThat(resolver.getClientAddress(request)).isEqualTo(InetAddress.ofLiteral(client));
    }

    @Test
    void withoutTheHeaderThePeerIsTheClient() {
        assertThat(resolver.getClientAddress(requestFrom(PROXY).build())).isEqualTo(InetAddress.ofLiteral(PROXY));
    }

    @Test
    void severalHeaderLinesAreReadAsOneList() {
        MockServerHttpRequest request = requestFrom(PROXY)
                .header("X-Forwarded-For", "192.0.2.66", "198.51.100.1", "10.0.0.2")
                .build();

        assertThat(resolver.getClientAddress(request)).isEqualTo(InetAddress.ofLiteral("198.51.100.1"));
    }

    @Test
    void withNoTrustedProxyTheHeaderIsIgnored() {
        MockServerHttpRequest request =
                requestFrom(PROXY).header("X-Forwarded-For", "198.51.100.1").build();

        assertThat(new ClientAddressResolver(List.of()).getClientAddress(request))
                .isEqualTo(InetAddress.ofLiteral(PROXY));
    }

    @Test
    void aRequestWithoutAPeerAddressIsCountedUnderTheUnspecifiedAddress() {
        MockServerHttpRequest request = MockServerHttpRequest.get("/v1/wallet").build();

        assertThat(resolver.getClientAddress(request)).isEqualTo(InetAddress.ofLiteral("0.0.0.0"));
    }

    @Test
    void aProxyNamedByAHostNameIsRefused() {
        assertThatThrownBy(() -> new ClientAddressResolver(List.of("proxy.example.org")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ipAddress proxy.example.org doesn't look like an IP Address. Is it a host name?");
    }
}
