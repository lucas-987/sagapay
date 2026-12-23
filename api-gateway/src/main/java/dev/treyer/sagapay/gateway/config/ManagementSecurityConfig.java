package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.reactive.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.userdetails.MapReactiveUserDetailsService;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.HttpBasicServerAuthenticationEntryPoint;

/**
 * Actuator answers on the management port only: health to anyone, the metrics to the scraper,
 * nothing else exposed. The application port serves no Actuator endpoint.
 */
@Configuration
@EnableConfigurationProperties(ScraperProperties.class)
class ManagementSecurityConfig {

    private static final String SCRAPER_ROLE = "SCRAPER";
    private static final String METRICS_REALM = "metrics";
    private static final String HEALTH_ENDPOINT_ID = "health";

    @Bean
    @Order(1)
    SecurityWebFilterChain managementSecurityFilterChain(ServerHttpSecurity http, ScraperProperties scraper) {
        var passwordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        var scrapers = new MapReactiveUserDetailsService(User.withUsername(scraper.username())
                .password(passwordEncoder.encode(scraper.password()))
                .roles(SCRAPER_ROLE)
                .build());
        var challenge = new HttpBasicServerAuthenticationEntryPoint();
        challenge.setRealm(METRICS_REALM);
        return http.securityMatcher(EndpointRequest.toAnyEndpoint())
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authenticationManager(new UserDetailsRepositoryReactiveAuthenticationManager(scrapers))
                .httpBasic(basic -> basic.authenticationEntryPoint(challenge))
                .authorizeExchange(exchanges -> exchanges
                        .matchers(EndpointRequest.to(HEALTH_ENDPOINT_ID))
                        .permitAll()
                        .anyExchange()
                        .hasRole(SCRAPER_ROLE))
                .build();
    }
}
