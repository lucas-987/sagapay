package dev.treyer.sagapay.orchestrator.security;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Gives the contexts of the tests the orchestrator's certificate, which it does not start without.
 * The test configuration asks for it, so a test that starts on the shipped configuration alone gets
 * none.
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
                                    "ORCHESTRATOR_CERTS_DIR",
                                    TestCertificates.shared()
                                            .resolve("transfer-orchestrator")
                                            .toString())));
        }
    }

    // After the configuration files are read.
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
