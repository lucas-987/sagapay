package dev.treyer.sagapay.ledger.security;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Gives the contexts of the tests the ledger's certificate, without which its gRPC server does not
 * start. The test configuration asks for it, so a test that starts on the shipped configuration
 * alone gets none.
 */
public class TestCertificatesEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final String REQUEST_PROPERTY = "test.certificates.generated";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getProperty(REQUEST_PROPERTY, Boolean.class, false)) {
            environment
                    .getPropertySources()
                    .addLast(new MapPropertySource(
                            "testCertificates",
                            Map.of(
                                    "LEDGER_CERTS_DIR",
                                    TestCertificates.shared()
                                            .resolve("ledger-accounts-service")
                                            .toString())));
        }
    }

    // After the configuration files are read.
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
