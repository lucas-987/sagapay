package dev.treyer.sagapay.fraud.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Actuator answers on the management port only: health to anyone, the metrics to the scraper,
 * nothing else exposed. The application port refuses every request, since this service has no
 * REST API.
 */
@Configuration
@EnableConfigurationProperties(ScraperProperties.class)
class ManagementSecurityConfig {

    private static final String SCRAPER_ROLE = "SCRAPER";
    private static final String METRICS_REALM = "metrics";
    private static final String HEALTH_ENDPOINT_ID = "health";

    @Bean
    @Order(1)
    SecurityFilterChain managementSecurityFilterChain(HttpSecurity http, ScraperProperties scraper) throws Exception {
        var passwordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        var scrapers = new InMemoryUserDetailsManager(User.withUsername(scraper.username())
                .password(passwordEncoder.encode(scraper.password()))
                .roles(SCRAPER_ROLE)
                .build());
        return http.securityMatcher(EndpointRequest.toAnyEndpoint())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .userDetailsService(scrapers)
                .httpBasic(basic ->
                        basic.authenticationEntryPoint(ManagementSecurityConfig::challengeForScraperCredential))
                .authorizeHttpRequests(auth -> auth.requestMatchers(EndpointRequest.to(HEALTH_ENDPOINT_ID))
                        .permitAll()
                        .anyRequest()
                        .hasRole(SCRAPER_ROLE))
                .build();
    }

    /**
     * Written straight on the response: a {@code sendError} would be forwarded to the error page,
     * which the application chain refuses, and the scraper would read a 403 for a 401.
     */
    private static void challengeForScraperCredential(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException failure) {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"" + METRICS_REALM + "\"");
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
    }

    @Bean
    @Order(2)
    SecurityFilterChain applicationPort(HttpSecurity http) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .build();
    }
}
