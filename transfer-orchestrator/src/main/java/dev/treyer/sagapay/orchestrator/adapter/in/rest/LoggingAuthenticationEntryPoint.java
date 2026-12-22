package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import io.opentelemetry.semconv.ErrorAttributes;
import io.opentelemetry.semconv.HttpAttributes;
import io.opentelemetry.semconv.UrlAttributes;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.logstash.logback.argument.StructuredArgument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.util.ArrayList;
import java.util.List;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Answers a call the security chain refuses exactly as Spring's bearer entry point does, and
 * records the refusal: the chain itself logs it at a level production does not keep, and an
 * authentication failure is a security event. Neither the token nor the query string is logged.
 */
public final class LoggingAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private static final Logger log = LoggerFactory.getLogger(LoggingAuthenticationEntryPoint.class);
    private static final String REFUSAL_MESSAGE = "request refused, no valid bearer token";

    private final BearerTokenAuthenticationEntryPoint bearerChallenge = new BearerTokenAuthenticationEntryPoint();

    @Override
    public void commence(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) {
        bearerChallenge.commence(request, response, authException);
        List<StructuredArgument> fields = new ArrayList<>();
        fields.add(kv(HttpAttributes.HTTP_REQUEST_METHOD.getKey(), request.getMethod()));
        fields.add(kv(UrlAttributes.URL_PATH.getKey(), request.getRequestURI()));
        if (authException instanceof OAuth2AuthenticationException bearerFailure) {
            fields.add(kv(
                    ErrorAttributes.ERROR_TYPE.getKey(),
                    bearerFailure.getError().getErrorCode()));
        }
        log.warn(REFUSAL_MESSAGE, fields.toArray());
    }
}
