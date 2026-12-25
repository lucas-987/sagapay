package dev.treyer.sagapay.ledger.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.grpc.server.security.AuthenticationProcessInterceptor;
import org.springframework.grpc.server.security.GrpcSecurity;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The gRPC API admits a service token only: a token of the realm, issued for the ledger and
 * carrying its write scope. The audience and the scope are rules of authorisation rather than of
 * the decoder, which checks what makes a token one of the realm's.
 */
@Configuration
@EnableConfigurationProperties(GrpcAuthProperties.class)
class GrpcAuthConfig {

    // The prefix Spring Security gives the scopes of a token when it maps them to authorities.
    private static final String SCOPE_AUTHORITY_PREFIX = "SCOPE_";

    @Bean
    @GlobalServerInterceptor
    // Inside the observation and the exception handling, so a refused call is traced with its status.
    @Order(100)
    AuthenticationProcessInterceptor grpcServiceTokenInterceptor(
            GrpcSecurity grpc, GrpcAuthProperties properties, OAuth2ResourceServerProperties resourceServerProperties)
            throws Exception {
        JwtDecoder decoder = serviceTokenDecoder(resourceServerProperties.getJwt());
        AuthorizationManager<Object> scope =
                AuthorityAuthorizationManager.hasAuthority(SCOPE_AUTHORITY_PREFIX + properties.scope());
        AuthorizationManager<Object> audience = (authentication, call) ->
                new AuthorizationDecision(authentication.get() instanceof JwtAuthenticationToken token
                        && token.getToken().getAudience() != null
                        && token.getToken().getAudience().contains(properties.audience()));
        return grpc.authenticationExtractor(new EmptyBearerTokenExtractor())
                .authorizeRequests(
                        requests -> requests.allRequests().access(AuthorizationManagers.allOf(scope, audience)))
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> jwt.decoder(decoder)))
                .build();
    }

    /**
     * A decoder of its own: the one Spring Boot builds always compares a token bound to a
     * certificate (RFC 8705) with the certificate of a servlet request, so it refuses every such
     * token on a gRPC call, which has none. The orchestrator's token is bound. Not a bean, which
     * would replace the decoder of the REST API.
     */
    private static JwtDecoder serviceTokenDecoder(OAuth2ResourceServerProperties.Jwt settings) {
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withJwkSetUri(settings.getJwkSetUri()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtTypeValidator.jwt(), new JwtTimestampValidator(), new JwtIssuerValidator(settings.getIssuerUri())));
        return decoder;
    }
}
