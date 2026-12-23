package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every endpoint is exposed here, so that what refuses them on the application port is the
 * security chain and not their absence.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "gateway.ledger-timeout-ms=" + GatewayTestBase.RESPONSE_TIMEOUT_MILLIS,
            "gateway.transfers-timeout-ms=" + GatewayTestBase.RESPONSE_TIMEOUT_MILLIS,
            "management.endpoints.web.exposure.include=*"
        })
class ActuatorTest extends GatewayTestBase {

    @ParameterizedTest(name = "{0} with no token")
    @ValueSource(
            strings = {
                "/actuator",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/health/readiness",
                "/actuator/prometheus",
                "/actuator/metrics",
                "/actuator/info",
                "/actuator/env",
                "/actuator/beans",
                "/actuator/loggers",
                "/actuator/configprops",
                "/actuator/gateway/routes"
            })
    void everyActuatorPathIsRefusedWithNoToken(String path) throws Exception {
        assertThat(get(path, null).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest(name = "{0} with a valid user token")
    @ValueSource(
            strings = {
                "/actuator",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/health/readiness",
                "/actuator/prometheus",
                "/actuator/metrics",
                "/actuator/info",
                "/actuator/env",
                "/actuator/beans",
                "/actuator/loggers",
                "/actuator/configprops",
                "/actuator/gateway/routes"
            })
    void everyActuatorPathIsRefusedWithAValidUserToken(String path) throws Exception {
        assertThat(get(path, TestTokens.valid()).statusCode()).isEqualTo(403);
    }

    @Test
    void aRefusedActuatorCallReachesNoService() throws Exception {
        get("/actuator/prometheus", TestTokens.valid());

        assertThat(TRANSFERS.received()).isEmpty();
        assertThat(LEDGER.received()).isEmpty();
    }
}
