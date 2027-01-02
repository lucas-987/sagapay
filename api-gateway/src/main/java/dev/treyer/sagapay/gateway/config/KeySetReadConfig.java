package dev.treyer.sagapay.gateway.config;

import dev.treyer.sagapay.gateway.filter.KeySetReadLimitFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.reactive.JwkSetUriReactiveJwtDecoderBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.function.LongSupplier;

/** Limits the reads of the decoder that Spring Boot builds, which keeps its other settings. */
@Configuration
@EnableConfigurationProperties(KeySetProperties.class)
class KeySetReadConfig {

    @Bean
    JwkSetUriReactiveJwtDecoderBuilderCustomizer keySetReadLimit(KeySetProperties keySet, LongSupplier nanoTimeSource) {
        WebClient limited = WebClient.builder()
                .filter(new KeySetReadLimitFilter(
                        Duration.ofMillis(keySet.minReadIntervalMs()),
                        Duration.ofMillis(keySet.readTimeoutMs()),
                        nanoTimeSource))
                .build();
        return decoder -> decoder.webClient(limited);
    }
}
