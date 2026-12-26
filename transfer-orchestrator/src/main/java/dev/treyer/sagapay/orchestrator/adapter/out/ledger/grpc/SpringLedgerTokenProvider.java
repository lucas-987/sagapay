package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import dev.treyer.sagapay.orchestrator.config.LedgerAuthProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ClientCredentialsOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * The orchestrator's token for the ledger, got with its certificate and bound to it (RFC 8705), then
 * kept until shortly before it expires. Calls arrive from executors, schedulers and listeners with no
 * request behind them, which the service-tier manager is made for. Concurrent callers near expiry may
 * each fetch a token: every one is valid, and the ledger client's circuit breaker bounds what an
 * identity provider outage costs. Messages never carry the answer of the identity provider. A renewed
 * certificate takes a new HTTP client, the TLS context of the previous one being fixed.
 */
@Component
class SpringLedgerTokenProvider implements LedgerTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(SpringLedgerTokenProvider.class);

    private static final String REGISTRATION_ID = "ledger";
    // The token type that carries the principal requires a key and an authority, whatever their
    // value: the flow only needs the principal's name.
    private static final String PRINCIPAL_KEY = "service";
    private static final String PRINCIPAL_AUTHORITY = "ROLE_SERVICE";
    private static final String TOKEN_FAILURE_MESSAGE_LOG_FIELD = "failure";

    private final Supplier<RestClient> restClientFactory;
    private final RestClientClientCredentialsTokenResponseClient tokenClient;
    private final AuthorizedClientServiceOAuth2AuthorizedClientManager authorizedClientManager;
    private final OAuth2AuthorizedClientService authorizedClients;
    // The client credentials grant has no user: the name only keys the cached token.
    private final String principalName;

    @Autowired
    SpringLedgerTokenProvider(LedgerAuthProperties properties, Clock clock, SslBundles bundles) {
        // Creating the context reads the certificate and the key: a file that cannot be read stops
        // the start, not the first transfer.
        this(
                () -> restClient(
                        properties, bundles.getBundle(properties.sslBundle()).createSslContext()),
                properties,
                clock);
    }

    SpringLedgerTokenProvider(RestClient restClient, LedgerAuthProperties properties, Clock clock) {
        this(() -> restClient, properties, clock);
    }

    private SpringLedgerTokenProvider(
            Supplier<RestClient> restClientFactory, LedgerAuthProperties properties, Clock clock) {
        this.restClientFactory = restClientFactory;
        this.principalName = properties.clientId();
        ClientRegistration registration = ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(properties.clientId())
                // The request carries the client id alone: the certificate of the TLS connection is
                // the credential. The library's token client refuses the method named
                // tls_client_auth unless a converter is added, and sends this very request for none.
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(properties.tokenUri().toString())
                .build();
        this.authorizedClients =
                new InMemoryOAuth2AuthorizedClientService(new InMemoryClientRegistrationRepository(registration));
        this.tokenClient = new RestClientClientCredentialsTokenResponseClient();
        tokenClient.setRestClient(restClientFactory.get());
        ClientCredentialsOAuth2AuthorizedClientProvider provider =
                new ClientCredentialsOAuth2AuthorizedClientProvider();
        provider.setAccessTokenResponseClient(tokenClient);
        provider.setClockSkew(Duration.ofMillis(properties.refreshSkewMs()));
        provider.setClock(clock);
        this.authorizedClientManager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                new InMemoryClientRegistrationRepository(registration), authorizedClients);
        this.authorizedClientManager.setAuthorizedClientProvider(provider);
    }

    /** The timeout bounds a caller whatever the identity provider does. */
    private static RestClient restClient(LedgerAuthProperties properties, SSLContext sslContext) {
        Duration timeout = Duration.ofMillis(properties.requestTimeoutMs());
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .sslContext(sslContext)
                .connectTimeout(timeout)
                .build());
        requestFactory.setReadTimeout(timeout);
        return withTokenConverters(RestClient.builder().requestFactory(requestFactory))
                .build();
    }

    /**
     * A client of our own replaces the library's, converters included: without these the answer
     * is not read as a token. The library's error handler is left out on purpose, so that a
     * refusal stays an HTTP failure whose body is never turned into a message.
     */
    static RestClient.Builder withTokenConverters(RestClient.Builder builder) {
        return builder.configureMessageConverters(converters -> {
            converters.addCustomConverter(new FormHttpMessageConverter());
            converters.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter());
        });
    }

    @Override
    public String token() {
        OAuth2AuthorizedClient client;
        try {
            client = authorizedClientManager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION_ID)
                    .principal(new AnonymousAuthenticationToken(
                            PRINCIPAL_KEY, principalName, AuthorityUtils.createAuthorityList(PRINCIPAL_AUTHORITY)))
                    .build());
        } catch (OAuth2AuthorizationException | IllegalArgumentException e) {
            // An answer the library cannot build a token from (a missing field) surfaces as the latter.
            LedgerTokenUnavailableException failure = new LedgerTokenUnavailableException(describe(e));
            log.warn("service token not obtained", kv(TOKEN_FAILURE_MESSAGE_LOG_FIELD, failure.getMessage()));
            throw failure;
        }
        if (client == null) {
            throw new LedgerTokenUnavailableException("token endpoint answered without a usable token");
        }
        return client.getAccessToken().getTokenValue();
    }

    @Override
    public void drop() {
        authorizedClients.removeAuthorizedClient(REGISTRATION_ID, principalName);
    }

    @Override
    public void renewCertificate() {
        tokenClient.setRestClient(restClientFactory.get());
        drop();
    }

    /** The exception's own text carries what the identity provider answered: only its kind is kept. */
    private static String describe(RuntimeException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ResourceAccessException) {
                return "token endpoint unreachable";
            }
            if (cause instanceof RestClientResponseException response) {
                return "token endpoint answered HTTP "
                        + response.getStatusCode().value();
            }
        }
        return "token endpoint answered without a usable token";
    }
}
