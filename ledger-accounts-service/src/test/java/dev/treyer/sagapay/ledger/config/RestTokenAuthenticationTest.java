package dev.treyer.sagapay.ledger.config;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.in.rest.LedgerContractResponses;
import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestTokens;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * REST accepts the realm's tokens and only those, and answers each with the token owner's own
 * data. The key set comes from a local server, so that what is checked is the decoder Spring
 * Boot builds from the settings, not a mock of it.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "spring.grpc.server.port=0")
class RestTokenAuthenticationTest {

    private static final KeySetServer IDENTITY_PROVIDER = new KeySetServer();

    private static final String API_PATH_PREFIX = "/v1/";

    @DynamicPropertySource
    static void realm(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY_PROVIDER::url);
    }

    @AfterAll
    static void stopIdentityProvider() {
        IDENTITY_PROVIDER.stop();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private AccountStorePort accounts;

    private HttpResponse<String> get(String pathAndQuery, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
        // Actuator and other paths outside the API have no contract to answer to.
        if (pathAndQuery.startsWith(API_PATH_PREFIX)) {
            LedgerContractResponses.assertMatchesTheContract(response);
        }
        return response;
    }

    private static String tokenOf(UUID account) {
        return TestTokens.token().subject(account.toString()).build();
    }

    @Test
    void aTokenOfTheRealmReachesTheUseCase() throws Exception {
        // 404, not 401: the request went past authentication to the unknown account.
        assertThat(get("/v1/wallet", tokenOf(UUID.randomUUID())).statusCode()).isEqualTo(404);
    }

    @Test
    void aTokenBoundToACertificateIsRefusedWithoutThatCertificate() throws Exception {
        String bound = TestTokens.token()
                .subject(UUID.randomUUID().toString())
                .boundToCertificate("sX9SdiHAq2HyXpHTmNh5GQ5AFDiUzXZmg3wH0dGdWqM")
                .build();

        assertThat(get("/v1/wallet", bound).statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> call(String method, String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertIsProblem(HttpResponse<String> response, int status, Map<String, Object> problem) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(JsonMapper.builder().build().readValue(response.body(), Map.class))
                .isEqualTo(problem);
    }

    @ParameterizedTest(name = "GET {0}")
    @ValueSource(strings = {"/v1/unknown", "/v1/accounts:close", "/v1"})
    void aSignedInUserSeesThatAnUnknownPathOfTheApiIsNotFound(String path) throws Exception {
        assertIsProblem(
                call("GET", path, tokenOf(UUID.randomUUID())),
                404,
                Map.of(
                        "title", "Not Found",
                        "status", 404,
                        "detail", "no resource at this path",
                        "instance", path,
                        "code", "RESOURCE_NOT_FOUND"));
    }

    @ParameterizedTest(name = "POST {0}")
    @ValueSource(strings = {"/v1/wallet", "/v1/accounts:lookup"})
    void aMethodAPathDoesNotAnswerIsRefusedAsNotAllowed(String path) throws Exception {
        HttpResponse<String> response = call("POST", path, tokenOf(UUID.randomUUID()));

        assertIsProblem(
                response,
                405,
                Map.of(
                        "title", "Method Not Allowed",
                        "status", 405,
                        "detail", "this path does not answer this method",
                        "instance", path,
                        "code", "METHOD_NOT_ALLOWED"));
        assertThat(response.headers().firstValue("Allow")).hasValue("GET");
    }

    @Test
    void anUnknownPathOfTheApiIsRefusedWithoutBodyToACallWithoutAToken() throws Exception {
        HttpResponse<String> response = call("GET", "/v1/unknown", null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertHasNoBody(response);
    }

    private static final String DECODING_FAILED = "An error occurred while attempting to decode the Jwt: ";

    /** Each kind of refused token, with the error description the challenge gives it: a pattern, since
     * the description of an expired token holds its expiry instant. */
    static Stream<Arguments> refusedCalls() {
        String account = UUID.randomUUID().toString();
        List<Arguments> tokens = List.of(
                Arguments.of("no token", null, null),
                Arguments.of(
                        "an expired token",
                        TestTokens.token().subject(account).expired().build(),
                        Pattern.quote(DECODING_FAILED + "Jwt expired at ")
                                + "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z"),
                Arguments.of(
                        "a token of another issuer",
                        TestTokens.token()
                                .subject(account)
                                .issuer("https://other.test/realms/other")
                                .build(),
                        Pattern.quote(DECODING_FAILED + "The iss claim is not valid")),
                Arguments.of(
                        "a token signed by another key",
                        TestTokens.token().subject(account).signedByAnotherKey().build(),
                        Pattern.quote(DECODING_FAILED + "Signed JWT rejected: Invalid signature")),
                Arguments.of(
                        "a token whose key id the realm does not publish",
                        TestTokens.token().subject(account).keyId("unknown-key").build(),
                        Pattern.quote(DECODING_FAILED
                                + "Signed JWT rejected: Another algorithm expected, or no matching key(s) found")),
                Arguments.of("a malformed token", "not-a-token", Pattern.quote(DECODING_FAILED + "Malformed token")));
        return Stream.of(
                        "/v1/wallet",
                        "/v1/wallet/postings",
                        "/v1/accounts:lookup?handle=nobody",
                        "/v1/accounts:lookupNames?ids=" + UUID.randomUUID())
                .flatMap(path -> tokens.stream().map(token -> {
                    Object[] kind = token.get();
                    return Arguments.of(path, kind[0], kind[1], kind[2]);
                }));
    }

    @ParameterizedTest(name = "{0} refuses {1}")
    @MethodSource("refusedCalls")
    void aCallWithoutAValidTokenIsRefused(String path, String kind, String token, String errorDescription)
            throws Exception {
        HttpResponse<String> response = get(path, token);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).matches(challengePattern(errorDescription)));
        assertHasNoBody(response);
    }

    /** A call without a token, whatever its method and path, inside the API or not. */
    static Stream<Arguments> callsWithoutToken() {
        return Stream.of(
                Arguments.of("GET", "/v1/accounts:lookup?handle=secret-handle", "/v1/accounts:lookup"),
                Arguments.of("POST", "/v1/accounts?handle=secret-handle", "/v1/accounts"),
                Arguments.of("GET", "/unknown?handle=secret-handle", "/unknown"));
    }

    @ParameterizedTest(name = "{0} {2} without a token is logged once")
    @MethodSource("callsWithoutToken")
    void aCallWithoutATokenIsLoggedOnceWithItsMethodAndPathAndNoErrorType(
            String method, String pathAndQuery, String path, CapturedOutput output) throws Exception {
        HttpResponse<String> response = call(method, pathAndQuery, null);

        assertThat(response.statusCode()).isEqualTo(401);
        Map<?, ?> refusal = theOnlyRefusalLogged(output);
        assertThat(refusal.get("level")).isEqualTo("WARN");
        assertThat(refusal.get("http.request.method")).isEqualTo(method);
        // The query is left out of the path: it can carry what the caller typed.
        assertThat(refusal.get("url.path")).isEqualTo(path);
        assertThat(refusal.containsKey("error.type")).isFalse();
    }

    /** A token the realm refuses, each kind built on its own. */
    static Stream<Arguments> refusedTokens() {
        String account = UUID.randomUUID().toString();
        return Stream.of(
                Arguments.of(
                        "an expired token",
                        TestTokens.token().subject(account).expired().build()),
                Arguments.of(
                        "a forged token",
                        TestTokens.token().subject(account).signedByAnotherKey().build()));
    }

    @ParameterizedTest(name = "{0} is logged once, with its bearer error and never itself")
    @MethodSource("refusedTokens")
    void aRefusedTokenIsLoggedOnceWithItsBearerErrorButNeverTheToken(String kind, String token, CapturedOutput output)
            throws Exception {
        HttpResponse<String> response = get("/v1/accounts:lookup?handle=secret-handle", token);

        assertThat(response.statusCode()).isEqualTo(401);
        Map<?, ?> refusal = theOnlyRefusalLogged(output);
        assertThat(refusal.get("level")).isEqualTo("WARN");
        assertThat(refusal.get("http.request.method")).isEqualTo("GET");
        assertThat(refusal.get("url.path")).isEqualTo("/v1/accounts:lookup");
        assertThat(refusal.get("error.type")).isEqualTo("invalid_token");
        assertThat(output.getOut()).doesNotContain(token);
    }

    private static Map<?, ?> theOnlyRefusalLogged(CapturedOutput output) {
        List<Map<?, ?>> refusals = Arrays.stream(output.getOut().split("\n"))
                .filter(line -> line.contains("request refused, no valid bearer token"))
                .<Map<?, ?>>map(line -> JsonMapper.builder().build().readValue(line, Map.class))
                .toList();
        assertThat(refusals).hasSize(1);
        return refusals.get(0);
    }

    /** The challenge Spring's bearer entry point writes: with the error of the token when there is one. */
    private String challengePattern(String errorDescription) {
        String resourceMetadata = Pattern.quote(
                "resource_metadata=\"http://localhost:" + port + "/.well-known/oauth-protected-resource\"");
        if (errorDescription == null) {
            return Pattern.quote("Bearer ") + resourceMetadata;
        }
        return Pattern.quote("Bearer error=\"invalid_token\", error_description=\"")
                + errorDescription
                + Pattern.quote("\", error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\", ")
                + resourceMetadata;
    }

    /** The cause of a refusal is in its challenge alone. */
    private static void assertHasNoBody(HttpResponse<String> response) {
        assertThat(response.body()).isEmpty();
    }

    @Test
    void aSignedInUserLooksAHandleUp() throws Exception {
        Account account = accounts.register(
                new Account(UUID.randomUUID(), "found-" + UUID.randomUUID(), "Found", "EUR", new BigDecimal("1.00")));

        HttpResponse<String> response =
                get("/v1/accounts:lookup?handle=" + account.getHandle(), tokenOf(UUID.randomUUID()));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonMapper.builder()
                        .build()
                        .readTree(response.body())
                        .get("accountId")
                        .asString())
                .isEqualTo(account.getId().toString());
    }

    @Test
    void aSignedInUserReadsNamesWhateverItsAccount() throws Exception {
        Account account = accounts.register(
                new Account(UUID.randomUUID(), "named-" + UUID.randomUUID(), "Named", "EUR", new BigDecimal("1.00")));

        HttpResponse<String> response =
                get("/v1/accounts:lookupNames?ids=" + account.getId(), tokenOf(UUID.randomUUID()));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonMapper.builder().build().readTree(response.body()).toString())
                .isEqualTo("{\"items\":[{\"accountId\":\"%s\",\"displayName\":\"Named\"}]}".formatted(account.getId()));
    }

    @Test
    void aCustomMethodIsMatchedWithoutAQueryString() throws Exception {
        HttpResponse<String> response = get("/v1/accounts:lookup", tokenOf(UUID.randomUUID()));

        // The refusal of the missing handle: the request reached the operation.
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(JsonMapper.builder().build().readValue(response.body(), Map.class))
                .isEqualTo(Map.of(
                        "title", "Bad Request",
                        "status", 400,
                        "detail", "Required parameter 'handle' is not present.",
                        "instance", "/v1/accounts:lookup",
                        "code", "MALFORMED_REQUEST"));
    }

    static Stream<String> subjectsThatAreNotAnAccount() {
        return Stream.of("service-account-test", "", "not-a-uuid", null);
    }

    @ParameterizedTest(name = "a subject of \"{0}\" is refused")
    @MethodSource("subjectsThatAreNotAnAccount")
    void aSubjectThatIsNotAnAccountIdIsRefused(String subject) throws Exception {
        String token = TestTokens.token().subject(subject).build();

        HttpResponse<String> response = get("/v1/wallet", token);

        assertThat(response.statusCode()).isEqualTo(401);
        assertHasNoBody(response);
    }

    @Test
    @Tag("M4-S04")
    @DisplayName("A wallet read always returns the caller's own wallet")
    void aWalletReadAlwaysReturnsTheCallersOwnWallet() throws Exception {
        Account user = accounts.register(
                new Account(UUID.randomUUID(), "own-" + UUID.randomUUID(), "Own", "EUR", new BigDecimal("100.00")));
        Account other = accounts.register(
                new Account(UUID.randomUUID(), "other-" + UUID.randomUUID(), "Other", "EUR", new BigDecimal("900.00")));

        HttpResponse<String> response = get("/v1/wallet?accountId=" + other.getId(), tokenOf(user.getId()));

        assertThat(response.statusCode()).isEqualTo(200);
        var wallet = JsonMapper.builder().build().readTree(response.body());
        assertThat(wallet.get("accountId").asString()).isEqualTo(user.getId().toString());
        assertThat(wallet.get("balance").get("amount").asString()).isEqualTo("100.0000");
    }

    @Test
    void postingsOfAnotherAccountAreNotReadableByNamingIt() throws Exception {
        Account user = accounts.register(
                new Account(UUID.randomUUID(), "own-" + UUID.randomUUID(), "Own", "EUR", new BigDecimal("1.00")));

        HttpResponse<String> response =
                get("/v1/wallet/postings?accountId=" + UUID.randomUUID(), tokenOf(user.getId()));

        // The unknown account named in the query would answer 404: the caller's own, empty, answers 200.
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonMapper.builder().build().readTree(response.body()).get("items"))
                .isEmpty();
    }

    @ParameterizedTest(name = "{0} is refused to everyone")
    @ValueSource(
            strings = {
                "/actuator",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/prometheus",
                "/actuator/metrics",
                "/actuator/info",
                "/anything-else"
            })
    void everyPathOutsideTheApiIsRefused(String path) throws Exception {
        HttpResponse<String> withoutToken = get(path, null);

        assertThat(withoutToken.statusCode()).isEqualTo(401);
        assertThat(withoutToken.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).matches(challengePattern(null)));
        assertHasNoBody(withoutToken);
        assertThat(get(path, tokenOf(UUID.randomUUID())).statusCode()).isEqualTo(403);
    }
}
