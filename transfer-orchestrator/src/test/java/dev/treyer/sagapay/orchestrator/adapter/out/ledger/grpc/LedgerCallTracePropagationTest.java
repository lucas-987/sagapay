package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import com.google.protobuf.Timestamp;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.PostTransferRequest;
import dev.treyer.sagapay.ledger.v1.PostTransferResponse;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.in.ApplyScreeningResultUseCase;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import dev.treyer.sagapay.orchestrator.security.TestJwtConfiguration;
import dev.treyer.sagapay.orchestrator.security.TestTokens;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * What the ledger receives, on the wire, when the orchestrator's background work calls it: the
 * trace of the request that started that work must be in the call's {@code traceparent} metadata,
 * or the ledger's spans and log lines land in another trace.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ledger.grpc.deadline-ms=5000")
@AutoConfigureTracing
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class, FixedLedgerTokenProvider.Configuration.class})
class LedgerCallTracePropagationTest {

    private static final UUID RECIPIENT = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000d1");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Metadata.Key<String> TRACEPARENT =
            Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER);

    /** The traceparent of the calls the ledger received, by "method:transfer id". */
    private static final Map<String, String> TRACEPARENT_RECEIVED = new ConcurrentHashMap<>();

    /** Carries the traceparent from the interceptor to the service methods. */
    private static final Context.Key<String> CURRENT_TRACEPARENT = Context.key("traceparent");

    private static final Server LEDGER = startLedger();

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplyScreeningResultUseCase fraudResults;

    @DynamicPropertySource
    static void ledgerAddress(DynamicPropertyRegistry registry) {
        registry.add("spring.grpc.client.channel.ledger.target", () -> "static://localhost:" + LEDGER.getPort());
    }

    @AfterAll
    static void stopLedger() {
        LEDGER.shutdownNow();
    }

    private static Server startLedger() {
        ServerInterceptor remember = new ServerInterceptor() {
            @Override
            public <Q, R> ServerCall.Listener<Q> interceptCall(
                    ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
                String traceparent = headers.get(TRACEPARENT);
                Context context =
                        Context.current().withValue(CURRENT_TRACEPARENT, traceparent == null ? "none" : traceparent);
                return Contexts.interceptCall(context, call, headers, next);
            }
        };
        try {
            return Grpc.newServerBuilderForPort(0, TestCertificates.loopbackLedgerCredentials())
                    .intercept(remember)
                    .addService(new LedgerServiceGrpc.LedgerServiceImplBase() {
                        @Override
                        public void reserveFunds(
                                ReserveFundsRequest request, StreamObserver<ReserveFundsResponse> response) {
                            TRACEPARENT_RECEIVED.put("reserve:" + request.getTransferId(), CURRENT_TRACEPARENT.get());
                            response.onNext(ReserveFundsResponse.newBuilder()
                                    .setStatus(ReserveFundsResponse.Status.STATUS_OK)
                                    .setReservationId(UUID.randomUUID().toString())
                                    .setExpiresAt(Timestamp.newBuilder()
                                            .setSeconds(Instant.now().getEpochSecond() + 600))
                                    .build());
                            response.onCompleted();
                        }

                        @Override
                        public void postTransfer(
                                PostTransferRequest request, StreamObserver<PostTransferResponse> response) {
                            TRACEPARENT_RECEIVED.put("post:" + request.getTransferId(), CURRENT_TRACEPARENT.get());
                            response.onNext(PostTransferResponse.getDefaultInstance());
                            response.onCompleted();
                        }
                    })
                    .build()
                    .start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("The reservation and the posting after a confirmation reach the ledger in the trace of their request")
    void theLedgerCallsOfTheBackgroundWorkCarryTheTraceOfTheirRequest() throws Exception {
        UUID sender = UUID.randomUUID();
        String sendingTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String confirmingTraceId = "0af7651916cd43dd8448eb211c80319c";

        String transferId = sendTransfer(sender, sendingTraceId);

        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(TRACEPARENT_RECEIVED).containsKey("reserve:" + transferId));
        assertThat(TRACEPARENT_RECEIVED.get("reserve:" + transferId))
                .matches("00-" + sendingTraceId + "-[0-9a-f]{16}-01");

        await().atMost(Duration.ofSeconds(10)).until(() -> "SCREENING".equals(statusOf(transferId)));
        fraudResults.applyScreeningResult(new ScreeningResult(
                UUID.randomUUID(),
                UUID.fromString(transferId),
                ScreeningDecision.FLAGGED,
                new BigDecimal("0.9000"),
                List.of("VELOCITY")));
        await().atMost(Duration.ofSeconds(10)).until(() -> "BLOCKED".equals(statusOf(transferId)));
        HttpResponse<String> confirmation = post(
                sender,
                "/v1/transfers/" + transferId + ":confirm",
                confirmingTraceId,
                "{\"verificationToken\": \"test-verification-code\"}");
        assertThat(confirmation.statusCode()).isEqualTo(202);

        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(TRACEPARENT_RECEIVED).containsKey("post:" + transferId));
        assertThat(TRACEPARENT_RECEIVED.get("post:" + transferId))
                .matches("00-" + confirmingTraceId + "-[0-9a-f]{16}-01");
    }

    private String statusOf(String transferId) {
        return jdbc.queryForObject(
                "select status from transfers where id = ?", String.class, UUID.fromString(transferId));
    }

    private HttpResponse<String> post(UUID sender, String path, String traceId, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + TestTokens.forSubject(sender))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String sendTransfer(UUID sender, String traceId) throws Exception {
        HttpResponse<String> response = post(
                sender,
                "/v1/transfers",
                traceId,
                "{\"toUserId\": \"" + RECIPIENT + "\", \"amount\": {\"currency\": \"EUR\", \"amount\": \"1.00\"}}");
        assertThat(response.statusCode()).isEqualTo(202);
        return (String) JSON.readValue(response.body(), Map.class).get("id");
    }
}
