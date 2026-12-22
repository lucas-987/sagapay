package dev.treyer.sagapay.ledger.config;

import io.grpc.Attributes;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.internal.GrpcHeaders;
import org.springframework.grpc.server.security.GrpcAuthenticationExtractor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

import java.util.Locale;

/**
 * Refuses a bearer scheme with no token as an authentication failure. Spring gRPC's own
 * extractor builds a token object from the empty value, which rejects it with an
 * {@code IllegalArgumentException}: no authentication failure, so the call would end
 * {@code INTERNAL} rather than {@code UNAUTHENTICATED}.
 *
 * <p>It runs before that extractor and leaves every other header to it.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
class EmptyBearerTokenExtractor implements GrpcAuthenticationExtractor {

    private static final String BEARER_SCHEME_AND_SPACE = "bearer ";

    @Override
    public @Nullable Authentication extract(Metadata headers, Attributes attributes, MethodDescriptor<?, ?> method) {
        String authorization = headers.get(GrpcHeaders.AUTHORIZATION_KEY);
        if (authorization != null
                && authorization.toLowerCase(Locale.ROOT).startsWith(BEARER_SCHEME_AND_SPACE)
                && authorization.substring(BEARER_SCHEME_AND_SPACE.length()).isBlank()) {
            throw new BadCredentialsException("empty bearer token");
        }
        return null;
    }
}
