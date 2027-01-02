package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;

/** The token provider wired as the service wires it, from the shipped {@code application.properties}. */
final class LedgerTokenProviderContext {

    private LedgerTokenProviderContext() {}

    static ConfigurableApplicationContext start(Path certificates, URI tokenUri) {
        return new SpringApplicationBuilder(
                        authConfiguration(),
                        ClockOfTheTest.class,
                        SpringLedgerTokenProvider.class,
                        SslAutoConfiguration.class,
                        PropertyPlaceholderAutoConfiguration.class)
                .web(WebApplicationType.NONE)
                .run(
                        "--spring.config.location=optional:classpath:/application.properties",
                        "--spring.config.import=optional:file:./no-such-file.properties",
                        "--ORCHESTRATOR_CLIENT_ID=transfer-orchestrator",
                        "--ORCHESTRATOR_CERTS_DIR=" + certificates,
                        "--OAUTH2_TOKEN_URI=" + tokenUri);
    }

    // Package-private in the configuration package.
    private static Class<?> authConfiguration() {
        try {
            return Class.forName("dev.treyer.sagapay.orchestrator.config.LedgerAuthConfig");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static class ClockOfTheTest {

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}
