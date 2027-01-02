package dev.treyer.sagapay.ledger.config;

import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.X509CertUtils;
import io.grpc.Attributes;
import io.grpc.Grpc;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.grpc.server.security.AuthenticationProcessInterceptor;
import org.springframework.grpc.server.security.CallContext;
import org.springframework.grpc.server.security.GrpcSecurity;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

/**
 * The gRPC API admits a service token only: a token of the realm, presented by the client whose
 * certificate it is bound to, issued for the ledger and carrying its write scope. The binding, the
 * audience and the scope are rules of authorisation rather than of the decoder, which checks what
 * makes a token one of the realm's.
 */
@Configuration
@EnableConfigurationProperties(GrpcAuthProperties.class)
class GrpcAuthConfig {

    // The prefix Spring Security gives the scopes of a token when it maps them to authorities.
    private static final String SCOPE_AUTHORITY_PREFIX = "SCOPE_";

    // The confirmation claim of a certificate-bound token and its certificate fingerprint (RFC 8705).
    private static final String CONFIRMATION_CLAIM = "cnf";
    private static final String CERTIFICATE_THUMBPRINT_MEMBER = "x5t#S256";

    @Bean
    @GlobalServerInterceptor
    // Inside the observation and the exception handling, so a refused call is traced with its status.
    @Order(100)
    AuthenticationProcessInterceptor grpcServiceTokenInterceptor(
            GrpcSecurity grpc, GrpcAuthProperties properties, OAuth2ResourceServerProperties resourceServerProperties)
            throws Exception {
        JwtDecoder decoder = serviceTokenDecoder(resourceServerProperties.getJwt());
        AuthorizationManager<Object> binding = (authentication, call) -> {
            if (authentication.get() instanceof JwtAuthenticationToken token
                    && call instanceof CallContext context
                    && isBoundToCertificateOf(token.getToken(), context.attributes())) {
                return new AuthorizationDecision(true);
            }
            // An invalid token rather than a denied access, so that the answer is UNAUTHENTICATED: a
            // caller that cannot prove the token is its own is not authenticated by it. A call with no
            // token at all is refused here too.
            throw new InvalidBearerTokenException("The token is not bound to the certificate of the connection.");
        };
        AuthorizationManager<Object> scope =
                AuthorityAuthorizationManager.hasAuthority(SCOPE_AUTHORITY_PREFIX + properties.scope());
        AuthorizationManager<Object> audience = (authentication, call) ->
                new AuthorizationDecision(authentication.get() instanceof JwtAuthenticationToken token
                        && token.getToken().getAudience() != null
                        && token.getToken().getAudience().contains(properties.audience()));
        return grpc.authenticationExtractor(new EmptyBearerTokenExtractor())
                .authorizeRequests(requests -> requests.allRequests()
                        // The binding first: an unbound token is refused as such, whatever it allows.
                        .access(AuthorizationManagers.allOf(binding, scope, audience)))
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> jwt.decoder(decoder)))
                .build();
    }

    private static boolean isBoundToCertificateOf(Jwt token, Attributes connection) {
        return token.getClaims().get(CONFIRMATION_CLAIM) instanceof Map<?, ?> confirmation
                && findCertificateThumbprint(connection)
                        .filter(thumbprint -> thumbprint.equals(confirmation.get(CERTIFICATE_THUMBPRINT_MEMBER)))
                        .isPresent();
    }

    /** Empty when the client proved no certificate, which settings of the port can allow. */
    private static Optional<String> findCertificateThumbprint(Attributes connection) {
        SSLSession session = connection.get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
        if (session == null) {
            return Optional.empty();
        }
        try {
            X509Certificate certificate = (X509Certificate) session.getPeerCertificates()[0];
            return Optional.ofNullable(X509CertUtils.computeSHA256Thumbprint(certificate))
                    .map(Base64URL::toString);
        } catch (SSLPeerUnverifiedException e) {
            return Optional.empty();
        }
    }

    /**
     * A decoder of its own: the one Spring Boot builds always compares a token bound to a
     * certificate (RFC 8705) with the certificate of a servlet request, so it refuses every such
     * token on a gRPC call, which has none. The gRPC API compares the certificate of its connection
     * itself. Not a bean, which would replace the decoder of the REST API.
     */
    private static JwtDecoder serviceTokenDecoder(OAuth2ResourceServerProperties.Jwt settings) {
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withJwkSetUri(settings.getJwkSetUri()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtTypeValidator.jwt(), new JwtTimestampValidator(), new JwtIssuerValidator(settings.getIssuerUri())));
        return decoder;
    }
}
