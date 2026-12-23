package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.in.rest.TransferContractResponses;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.security.TestJwtConfiguration;
import dev.treyer.sagapay.orchestrator.security.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
class ResourceServerSecurityTest {

    private static final UUID OWNER = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000a1");
    private static final UUID OTHER_USER = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000b2");
    private static final UUID RECIPIENT = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000c3");
    private static final String BODY = """
            {"toUserId": "%s", "amount": {"currency": "EUR", "amount": "12.00"}}""".formatted(RECIPIENT);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    private static final String API_PATH_PREFIX = "/v1/";

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        // Actuator and other paths outside the API have no contract to answer to.
        if (path.startsWith(API_PATH_PREFIX)) {
            TransferContractResponses.assertMatchesTheContract(response);
        }
        return response;
    }

    private HttpResponse<String> initiateTransfer(String token, String claimedUserId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/transfers"))
                .POST(HttpRequest.BodyPublishers.ofString(BODY))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (claimedUserId != null) {
            request.header("X-User-Id", claimedUserId);
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        TransferContractResponses.assertMatchesTheContract(response);
        return response;
    }

    private int transferCount() {
        return jdbc.queryForObject("select count(*) from transfers", Integer.class);
    }

    @Test
    @Tag("M4-S03")
    @DisplayName("A transfer is sent by the owner of the token, whatever the request claims")
    void aTransferIsSentByTheOwnerOfTheTokenWhateverTheRequestClaims() throws Exception {
        when(ledgerFunds.reserveFunds(any(), any(), any(), any(Money.class)))
                .thenThrow(new LedgerUnavailableException(new RuntimeException("down")));

        HttpResponse<String> response = initiateTransfer(TestTokens.forSubject(OWNER), OTHER_USER.toString());

        assertThat(response.statusCode()).isEqualTo(202);
        // id and timestamps are generated: only the sender of the answer is compared
        assertThat(JSON.readValue(response.body(), Map.class).get("senderId")).isEqualTo(OWNER.toString());
        List<String> senders = jdbc.queryForList(
                "select sender_id::text from transfers where recipient_id = ?", String.class, RECIPIENT);
        assertThat(senders).containsExactly(OWNER.toString());
        verify(ledgerFunds, timeout(5000)).reserveFunds(any(), eq(OWNER), any(), any(Money.class));
        verify(ledgerFunds, never()).reserveFunds(any(), eq(OTHER_USER), any(), any(Money.class));
    }

    private static final String DECODING_FAILED = "An error occurred while attempting to decode the Jwt: ";

    /** Each kind of refused token, with the error description the challenge gives it: a pattern, since the
     * description of an expired token holds its expiry instant. */
    private enum BadToken {
        NONE(owner -> null, null),
        EXPIRED(
                TestTokens::expiredFor,
                Pattern.quote(DECODING_FAILED + "Jwt expired at ") + "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z"),
        BAD_SIGNATURE(
                TestTokens::signedByAnotherKey,
                Pattern.quote(DECODING_FAILED + "Signed JWT rejected: Invalid signature")),
        WRONG_ISSUER(TestTokens::fromAnotherIssuer, Pattern.quote(DECODING_FAILED + "The iss claim is not valid"));

        private final Function<UUID, String> token;
        private final String errorDescription;

        BadToken(Function<UUID, String> token, String errorDescription) {
            this.token = token;
            this.errorDescription = errorDescription;
        }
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
    private static void assertIsRefusedWithoutBody(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).isEmpty();
    }

    private record Endpoint(String method, String path, String body) {
        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    private static final UUID SOME_TRANSFER = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000d4");

    private static final List<Endpoint> USER_ENDPOINTS = List.of(
            new Endpoint("GET", "/v1/transfers", null),
            new Endpoint("GET", "/v1/transfers/" + SOME_TRANSFER, null),
            new Endpoint("POST", "/v1/transfers/" + SOME_TRANSFER + ":confirm", "{\"verificationToken\": \"x\"}"),
            new Endpoint("POST", "/v1/transfers", BODY));

    static Stream<Arguments> everyEndpointWithEveryBadToken() {
        return USER_ENDPOINTS.stream()
                .flatMap(endpoint -> Stream.of(BadToken.values()).map(bad -> Arguments.of(endpoint, bad)));
    }

    @ParameterizedTest(name = "{0} with {1}")
    @MethodSource("everyEndpointWithEveryBadToken")
    void everyUserEndpointAnswers401WithoutAValidToken(Endpoint endpoint, BadToken bad) throws Exception {
        int before = transferCount();

        HttpResponse<String> response =
                send(endpoint.method(), endpoint.path(), bad.token.apply(OWNER), endpoint.body());

        assertIsRefusedWithoutBody(response);
        assertThat(response.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).matches(challengePattern(bad.errorDescription)));
        assertThat(transferCount()).isEqualTo(before);
        verify(ledgerFunds, never()).reserveFunds(any(), any(), any(), any(Money.class));
    }

    /** A call without a token, whatever its method and path, inside the API or not. */
    static Stream<Arguments> callsWithoutToken() {
        return Stream.of(
                Arguments.of("GET", "/v1/transfers?pageToken=secret-cursor", "/v1/transfers"),
                Arguments.of("POST", "/v1/transfers?pageToken=secret-cursor", "/v1/transfers"),
                Arguments.of("GET", "/unknown?pageToken=secret-cursor", "/unknown"));
    }

    @ParameterizedTest(name = "{0} {2} without a token is logged once")
    @MethodSource("callsWithoutToken")
    void aCallWithoutATokenIsLoggedOnceWithItsMethodAndPathAndNoErrorType(
            String method, String pathAndQuery, String path, CapturedOutput output) throws Exception {
        HttpResponse<String> response = send(method, pathAndQuery, null, null);

        assertThat(response.statusCode()).isEqualTo(401);
        Map<?, ?> refusal = theOnlyRefusalLogged(output);
        assertThat(refusal.get("level")).isEqualTo("WARN");
        assertThat(refusal.get("http.request.method")).isEqualTo(method);
        // The query is left out of the path: it can carry what the caller typed.
        assertThat(refusal.get("url.path")).isEqualTo(path);
        assertThat(refusal.containsKey("error.type")).isFalse();
    }

    @ParameterizedTest(name = "{0} is logged once, with its bearer error and never itself")
    @EnumSource(
            value = BadToken.class,
            names = {"EXPIRED", "BAD_SIGNATURE"})
    void aRefusedTokenIsLoggedOnceWithItsBearerErrorButNeverTheToken(BadToken bad, CapturedOutput output)
            throws Exception {
        String token = bad.token.apply(OWNER);

        HttpResponse<String> response = send("GET", "/v1/transfers?pageToken=secret-cursor", token, null);

        assertThat(response.statusCode()).isEqualTo(401);
        Map<?, ?> refusal = theOnlyRefusalLogged(output);
        assertThat(refusal.get("level")).isEqualTo("WARN");
        assertThat(refusal.get("http.request.method")).isEqualTo("GET");
        assertThat(refusal.get("url.path")).isEqualTo("/v1/transfers");
        assertThat(refusal.get("error.type")).isEqualTo("invalid_token");
        assertThat(output.getOut()).doesNotContain(token);
    }

    private static Map<?, ?> theOnlyRefusalLogged(CapturedOutput output) {
        List<Map<?, ?>> refusals = Arrays.stream(output.getOut().split("\n"))
                .filter(line -> line.contains("request refused, no valid bearer token"))
                .<Map<?, ?>>map(line -> JSON.readValue(line, Map.class))
                .toList();
        assertThat(refusals).hasSize(1);
        return refusals.get(0);
    }

    @Test
    void aTokenWhoseSubjectIsNotAnAccountIdAnswers401AndCreatesNothing() throws Exception {
        int before = transferCount();

        HttpResponse<String> response = initiateTransfer(TestTokens.forSubject("not-a-uuid"), null);

        assertIsRefusedWithoutBody(response);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        assertThat(transferCount()).isEqualTo(before);
        verify(ledgerFunds, never()).reserveFunds(any(), any(), any(), any(Money.class));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/actuator",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/prometheus",
                "/actuator/metrics",
                "/unknown",
                "/error"
            })
    void everyPathOutsideTheTransferApiIsRefusedWithoutAToken(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, null, null);

        assertIsRefusedWithoutBody(response);
        assertThat(response.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).matches(challengePattern(null)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/actuator",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/prometheus",
                "/actuator/metrics",
                "/unknown",
                "/error"
            })
    void everyPathOutsideTheTransferApiIsRefusedToASignedInUser(String path) throws Exception {
        assertThat(send("GET", path, TestTokens.forSubject(OWNER), null).statusCode())
                .isEqualTo(403);
    }

    private HttpResponse<String> call(String method, String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertIsProblem(HttpResponse<String> response, int status, Map<String, Object> problem) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(JSON.readValue(response.body(), Map.class)).isEqualTo(problem);
    }

    @ParameterizedTest(name = "GET {0}")
    @ValueSource(strings = {"/v1/unknown", "/v1"})
    void aSignedInUserSeesThatAnUnknownPathOfTheApiIsNotFound(String path) throws Exception {
        HttpResponse<String> response = call("GET", path, TestTokens.forSubject(OWNER));

        assertIsProblem(
                response,
                404,
                Map.of(
                        "title", "Not Found",
                        "status", 404,
                        "detail", "no resource at this path",
                        "instance", path,
                        "code", "RESOURCE_NOT_FOUND"));
    }

    static Stream<Arguments> methodsAPathDoesNotAnswer() {
        return Stream.of(
                Arguments.of("DELETE", "/v1/transfers/" + SOME_TRANSFER),
                Arguments.of("POST", "/v1/transfers/" + SOME_TRANSFER + ":cancel"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("methodsAPathDoesNotAnswer")
    void aMethodAPathDoesNotAnswerIsRefusedAsNotAllowed(String method, String path) throws Exception {
        HttpResponse<String> response = call(method, path, TestTokens.forSubject(OWNER));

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
        assertIsRefusedWithoutBody(call("GET", "/v1/unknown", null));
    }

    /** A signed-in call that no contract declares, so its answer is not checked against them. */
    private int statusOfAnUncontractedCall(String method, String path) throws Exception {
        return call(method, path, TestTokens.forSubject(OWNER)).statusCode();
    }

    @ParameterizedTest(name = "query \"{0}\"")
    @ValueSource(strings = {"", "?source=retry"})
    void aCustomMethodIsMatchedAndItsIdEndsAtTheColon(String query) throws Exception {
        HttpResponse<String> response = send(
                "POST",
                "/v1/transfers/" + SOME_TRANSFER + ":confirm" + query,
                TestTokens.forSubject(OWNER),
                "{\"verificationToken\": \"x\"}");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(JSON.readValue(response.body(), Map.class).get("detail"))
                .isEqualTo("unknown transfer " + SOME_TRANSFER);
    }

    static Stream<Arguments> pathsWithAVerbSegment() {
        return Stream.of(
                Arguments.of("POST", "/v1/transfers/" + SOME_TRANSFER + "/confirm"),
                Arguments.of("GET", "/v1/stream/activity"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("pathsWithAVerbSegment")
    void aPathWithAVerbSegmentAnswers404ToASignedInUser(String method, String path) throws Exception {
        assertThat(statusOfAnUncontractedCall(method, path)).isEqualTo(404);
    }

    @Test
    void aSignedInUserSeesTheRealStatusOfARequestSpringRejectsBeforeTheController() throws Exception {
        HttpResponse<String> response = send("POST", "/v1/transfers", TestTokens.forSubject(OWNER), "{not json");

        assertThat(response.statusCode()).isEqualTo(400);
    }
}
