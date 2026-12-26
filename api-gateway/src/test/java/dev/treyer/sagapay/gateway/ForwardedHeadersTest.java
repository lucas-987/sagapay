package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.ManualNanoClock;
import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * On a platform such as Kubernetes, Spring Boot would by default let the server replace the peer
 * address with the one a forwarding header claims.
 */
@Import(ManualNanoClock.Configuration.class)
@TestPropertySource(
        properties = {
            "spring.main.cloud-platform=kubernetes",
            "gateway.address-limit.requests-per-second=1",
            "gateway.address-limit.burst=2"
        })
class ForwardedHeadersTest extends GatewayTestBase {

    @Test
    void onKubernetesAnInventedForwardingHeaderStillDoesNotChangeTheAddressOfAClient() throws Exception {
        List<Integer> statuses = new ArrayList<>();
        for (int number = 0; number < 3; number++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/wallet"))
                    .header("Authorization", "Bearer " + TestTokens.valid())
                    .header("X-Forwarded-For", "198.51.100." + number)
                    .header("Forwarded", "for=198.51.100." + number)
                    .build();
            statuses.add(send(request).statusCode());
        }

        assertThat(statuses).containsExactly(200, 200, 429);
    }
}
