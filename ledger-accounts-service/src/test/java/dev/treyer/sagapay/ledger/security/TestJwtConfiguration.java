package dev.treyer.sagapay.ledger.security;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Points the decoders that read the realm's keys at a local server publishing the test key, and at
 * the test issuer, for the tests that sign in but do not test the decoders.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestJwtConfiguration {

    @Bean(destroyMethod = "stop")
    KeySetServer testKeySetServer() {
        return new KeySetServer();
    }

    @Bean
    DynamicPropertyRegistrar testRealm(KeySetServer testKeySetServer) {
        return registry -> {
            registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
            registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", testKeySetServer::url);
        };
    }
}
