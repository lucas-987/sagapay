package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.ManualNanoClock;
import dev.treyer.sagapay.gateway.support.TestIdentityProvider;
import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Tokens that name unknown keys, sent by a caller the limit per address does not stop. */
@Import(ManualNanoClock.Configuration.class)
@TestPropertySource(properties = "gateway.address-limit.burst=1000")
class UnknownKeyTest extends GatewayTestBase {

    @Autowired
    private ManualNanoClock clock;

    private int statusFor(String token) throws IOException, InterruptedException {
        return get("/v1/wallet", token).statusCode();
    }

    @Test
    void manyUnknownKeysReadTheKeySetOnceUntilTheIntervalHasPassed() throws Exception {
        int readsBefore = TestIdentityProvider.countKeySetReads();

        for (int number = 0; number < 20; number++) {
            assertThat(statusFor(TestTokens.withAnUnknownKeyId("invented-" + number)))
                    .isEqualTo(401);
        }
        assertThat(statusFor(TestTokens.valid())).isEqualTo(200);
        clock.advance(Duration.ofSeconds(10).minusNanos(1));
        assertThat(statusFor(TestTokens.withAnUnknownKeyId("invented-late"))).isEqualTo(401);

        assertThat(TestIdentityProvider.countKeySetReads() - readsBefore).isEqualTo(1);

        clock.advance(Duration.ofNanos(1));
        assertThat(statusFor(TestTokens.withAnUnknownKeyId("invented-later"))).isEqualTo(401);

        assertThat(TestIdentityProvider.countKeySetReads() - readsBefore).isEqualTo(2);
    }
}
