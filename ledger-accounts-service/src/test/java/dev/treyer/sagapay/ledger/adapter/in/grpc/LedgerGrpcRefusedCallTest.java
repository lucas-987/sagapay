package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.security.TestJwtConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.opentelemetry.api.trace.SpanKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * A call refused for its token is a security event: the ledger writes one line for it, in the trace
 * of the call, saying which call and why, with nothing of the token.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@AutoConfigureTestGrpcTransport
@AutoConfigureTracing
@Import({
    TestcontainersConfiguration.class,
    TestJwtConfiguration.class,
    LedgerGrpcServerSpanTest.Recording.class,
    TestGrpcCertificateConfiguration.class
})
class LedgerGrpcRefusedCallTest {

    private static final String GET_BALANCE = "sagapay.ledger.v1.LedgerService/GetBalance";
    private static final String SUBJECT = "subject-claim-value";

    /** What the encoder writes on every line, whatever the event. */
    private static final List<String> ENCODER_FIELDS = List.of(
            "@timestamp",
            "@version",
            "logger_name",
            "thread_name",
            "level_value",
            "spanId",
            "service",
            "version",
            "tenant",
            "SERVICE_NAME",
            "SERVICE_VERSION");

    @Autowired
    private GrpcChannelFactory channelFactory;

    @Autowired
    private AccountJpaRepository accounts;

    @Autowired
    private LedgerGrpcServerSpanTest.RecordingSpanProcessor spans;

    @BeforeEach
    void forgetEarlierSpans() {
        spans.forget();
    }

    private void getBalance(String accountId, String authorization) {
        Metadata headers = new Metadata();
        if (authorization != null) {
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), authorization);
        }
        LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .getBalance(
                        GetBalanceRequest.newBuilder().setAccountId(accountId).build());
    }

    private static String bearer(TestTokens.Builder token) {
        return "Bearer " + token.subject(SUBJECT).build();
    }

    static Stream<Arguments> unauthenticatedCalls() {
        return Stream.of(
                Arguments.of("no token", null),
                Arguments.of("an empty token", "Bearer "),
                Arguments.of("another scheme", "Basic dXNlcjpwYXNz"),
                Arguments.of(
                        "an expired token", bearer(TestTokens.serviceToken().expired())),
                Arguments.of("a forged token", bearer(TestTokens.serviceToken().signedByAnotherKey())),
                Arguments.of("a token bound to no certificate", bearer(TestTokens.token())),
                Arguments.of(
                        "a token bound to another certificate",
                        bearer(TestTokens.token().boundToCertificate("thumbprint-claim-value"))));
    }

    @ParameterizedTest(name = "a call with {0} is logged once as having no valid service token")
    @MethodSource("unauthenticatedCalls")
    void aCallWithoutAValidTokenIsLoggedOnce(String ignoredName, String authorization, CapturedOutput output) {
        assertRefused(authorization, Status.Code.UNAUTHENTICATED, "Authentication failed");

        assertThat(theOnlyRefusalLogged(output))
                .isEqualTo(Map.of(
                        "level", "WARN",
                        "message", "rpc refused, no valid service token",
                        "rpc.service", "sagapay.ledger.v1.LedgerService",
                        "rpc.method", "GetBalance",
                        "rpc.grpc.status_code", 16,
                        "error.type", "invalid_token",
                        "traceId", theServerTraceId(spans, GET_BALANCE)));
        assertHoldsNothingOfTheToken(output, authorization);
    }

    static Stream<Arguments> deniedCalls() {
        return Stream.of(
                Arguments.of(
                        "for another audience", bearer(TestTokens.serviceToken().audience("audience-claim-value"))),
                Arguments.of(
                        "without the scope", bearer(TestTokens.serviceToken().scope("scope-claim-value"))));
    }

    @ParameterizedTest(name = "a call with a token {0} is logged once as lacking the required access")
    @MethodSource("deniedCalls")
    void aCallWhoseTokenLacksTheRequiredAccessIsLoggedOnce(
            String ignoredName, String authorization, CapturedOutput output) {
        assertRefused(authorization, Status.Code.PERMISSION_DENIED, "Access denied");

        assertThat(theOnlyRefusalLogged(output))
                .isEqualTo(Map.of(
                        "level", "WARN",
                        "message", "rpc refused, token lacks the required access",
                        "rpc.service", "sagapay.ledger.v1.LedgerService",
                        "rpc.method", "GetBalance",
                        "rpc.grpc.status_code", 7,
                        "traceId", theServerTraceId(spans, GET_BALANCE)));
        assertHoldsNothingOfTheToken(output, authorization);
    }

    @Test
    void aSuccessfulCallWritesNoRefusalLine(CapturedOutput output) {
        UUID account = accounts.save(
                        new Account("test-" + UUID.randomUUID(), "Test User", "EUR", new BigDecimal("1.0000")))
                .getId();

        getBalance(account.toString(), bearer(TestTokens.serviceToken()));
        // Ends this call's span before the next test forgets the earlier ones.
        theServerTraceId(spans, GET_BALANCE);

        assertThat(output.getOut()).doesNotContain("rpc refused");
    }

    @Test
    void aCallTheBusinessRefusesWritesNoRefusalLine(CapturedOutput output) {
        assertThatThrownBy(() -> getBalance(UUID.randomUUID().toString(), bearer(TestTokens.serviceToken())))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND));
        theServerTraceId(spans, GET_BALANCE);

        assertThat(output.getOut()).doesNotContain("rpc refused");
    }

    /** The server span may end just after the client has its answer. */
    static String theServerTraceId(LedgerGrpcServerSpanTest.RecordingSpanProcessor spans, String spanName) {
        return await().until(
                        () -> spans.endedSpans().stream()
                                .filter(span -> span.getKind() == SpanKind.SERVER)
                                .filter(span -> span.getName().equals(spanName))
                                .findFirst(),
                        Optional::isPresent)
                .orElseThrow()
                .getTraceId();
    }

    private void assertRefused(String authorization, Status.Code code, String description) {
        assertThatThrownBy(() -> getBalance(UUID.randomUUID().toString(), authorization))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(code);
                    assertThat(e.getStatus().getDescription()).isEqualTo(description);
                });
    }

    /** The line without the encoder's own fields: what is left is all the event says. */
    static Map<String, Object> theOnlyRefusalLogged(CapturedOutput output) {
        List<String> lines = Arrays.stream(output.getOut().split("\n"))
                .filter(line -> line.contains("rpc refused"))
                .toList();
        assertThat(lines).hasSize(1);
        Map<String, Object> fields = new LinkedHashMap<>();
        JsonMapper.builder()
                .build()
                .readValue(lines.get(0), Map.class)
                .forEach((name, value) -> fields.put((String) name, value));
        fields.keySet().removeAll(ENCODER_FIELDS);
        return fields;
    }

    private static void assertHoldsNothingOfTheToken(CapturedOutput output, String authorization) {
        assertThat(output.getOut()).doesNotContain(SUBJECT, "audience-claim-value", "scope-claim-value");
        String credential = authorization == null ? "" : authorization.substring(authorization.indexOf(' ') + 1);
        if (!credential.isEmpty()) {
            assertThat(output.getOut()).doesNotContain(credential);
        }
    }
}
