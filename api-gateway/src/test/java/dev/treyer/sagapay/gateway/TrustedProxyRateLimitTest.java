package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.ManualNanoClock;
import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The limit per address behind a trusted proxy: the client is the one the proxy reports. */
@ExtendWith(OutputCaptureExtension.class)
@Import(ManualNanoClock.Configuration.class)
@TestPropertySource(
        properties = {
            "gateway.address-limit.requests-per-second=1",
            "gateway.address-limit.burst=2",
            "gateway.address-limit.trusted-proxies=127.0.0.1,10.0.0.0/8"
        })
class TrustedProxyRateLimitTest extends GatewayTestBase {

    private List<Integer> statuses(int requests, String... forwardedFor) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/wallet"))
                .header("Authorization", "Bearer " + TestTokens.valid());
        for (String entry : forwardedFor) {
            request.header("X-Forwarded-For", entry);
        }
        List<Integer> statuses = new ArrayList<>();
        for (int number = 0; number < requests; number++) {
            statuses.add(send(request.build()).statusCode());
        }
        return statuses;
    }

    @Test
    void eachClientTheProxyReportsHasItsOwnAllowance() throws Exception {
        assertThat(statuses(3, "198.51.100.1")).containsExactly(200, 200, 429);
        assertThat(statuses(1, "198.51.100.2")).containsExactly(200);
    }

    @Test
    void entriesAClientPutBeforeTheOneOfTheProxyDoNotChangeItsAddress() throws Exception {
        assertThat(statuses(1, "192.0.2.1, 198.51.100.3")).containsExactly(200);
        assertThat(statuses(1, "192.0.2.2", "198.51.100.3")).containsExactly(200);

        assertThat(statuses(1, "192.0.2.3, 198.51.100.3, 10.0.0.2")).containsExactly(429);
    }

    @Test
    void theRefusalLineNamesTheClientThatTheProxyReports(CapturedOutput output) throws Exception {
        assertThat(statuses(3, "198.51.100.4")).containsExactly(200, 200, 429);

        assertThat(output.getOut()
                        .lines()
                        .filter(line -> line.startsWith("{"))
                        .map(line -> JsonMapper.shared().readTree(line))
                        .filter(line ->
                                line.path("message").asString().equals("requests refused, address above its limit"))
                        .map(line -> line.path("client.address").asString()))
                .containsExactly("198.51.100.4");
    }

    @Test
    void withoutTheHeaderTheProxyItselfIsCounted() throws Exception {
        assertThat(statuses(3)).containsExactly(200, 200, 429);
    }
}
