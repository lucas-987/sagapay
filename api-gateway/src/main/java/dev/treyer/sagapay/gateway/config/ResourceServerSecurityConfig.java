package dev.treyer.sagapay.gateway.config;

import dev.treyer.sagapay.gateway.filter.AddressRateLimitWebFilter;
import dev.treyer.sagapay.gateway.filter.AddressRateLimiter;
import dev.treyer.sagapay.gateway.filter.ClientAddressResolver;
import dev.treyer.sagapay.gateway.filter.RefusedAddressLog;
import dev.treyer.sagapay.gateway.filter.UserLimitAvailability;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Each address is limited before its token is verified, each user after. Every routed call carries
 * a token. Every other path, Actuator's included, is refused to everyone: Actuator lives on the
 * management port, see {@code ManagementSecurityConfig}.
 */
@Configuration
@EnableConfigurationProperties(AddressRateLimitProperties.class)
public class ResourceServerSecurityConfig {

    @Bean
    LongSupplier nanoTimeSource() {
        return System::nanoTime;
    }

    @Bean
    SecurityWebFilterChain resourceServerSecurityFilterChain(
            ServerHttpSecurity http,
            AddressRateLimitProperties addressLimit,
            LongSupplier nanoTimeSource,
            UserRateLimitRedisConfig userRateLimitRedisConfig,
            JsonMapper jsonMapper,
            UserLimitAvailability userLimitAvailability) {
        // Not a bean: as one, it would also filter every request outside this chain.
        var addressRateLimit = new AddressRateLimitWebFilter(
                new ClientAddressResolver(addressLimit.trustedProxies()),
                new AddressRateLimiter(
                        addressLimit.requestsPerSecond(),
                        addressLimit.burst(),
                        addressLimit.maxTrackedAddresses(),
                        addressLimit.exemptAddresses(),
                        nanoTimeSource),
                new RefusedAddressLog(
                        Duration.ofMillis(addressLimit.refusalLogIntervalMs()),
                        addressLimit.maxTrackedAddresses(),
                        nanoTimeSource),
                jsonMapper);
        return http.addFilterBefore(addressRateLimit, SecurityWebFiltersOrder.AUTHENTICATION)
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers("/v1/**")
                        .authenticated()
                        .anyExchange()
                        .denyAll())
                .addFilterAfter(
                        userRateLimitRedisConfig.newUserRateLimitFilter(jsonMapper, userLimitAvailability),
                        SecurityWebFiltersOrder.AUTHORIZATION)
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()))
                .build();
    }
}
