package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.in.ApplyScreeningResultUseCase;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.security.TestJwtConfiguration;
import dev.treyer.sagapay.orchestrator.security.TestTokens;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/** The 202 does not wait for the background work, which still belongs to the trace of the request. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTracing
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
class TransferTracePropagationTest {

    private static final UUID RECIPIENT = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000d1");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();

    /** The trace the code saw when the mocked call was made, by transfer id. */
    private final Map<String, String> traceIdSeenBy = new ConcurrentHashMap<>();

    @LocalServerPort
    private int port;

    @Autowired
    private Tracer tracer;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplyScreeningResultUseCase fraudResults;

    @BeforeEach
    void ledgerReservesAndRecordsTheTrace() {
        when(ledgerFunds.reserveFunds(anyString(), any(), any(), any(Money.class)))
                .thenAnswer(call -> {
                    traceIdSeenBy.put(call.getArgument(0), currentTraceId());
                    return new TransferReservationResult.Ok(
                            UUID.randomUUID(), Instant.now().plusSeconds(600));
                });
    }

    private HttpResponse<String> post(UUID sender, String path, String traceId, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + TestTokens.forSubject(sender))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01");
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("The reservation in the ledger runs in the trace of the request that sent the transfer")
    void theReservationRunsInTheTraceOfTheRequest() throws Exception {
        UUID sender = UUID.randomUUID();
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";

        String transferId = sendTransfer(sender, traceId);

        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(traceIdSeenBy).containsEntry(transferId, traceId));
    }

    @Test
    @DisplayName("The posting after a confirmation runs in the trace of the confirming request")
    void thePostingAfterAConfirmationRunsInTheTraceOfTheRequest() throws Exception {
        UUID sender = UUID.randomUUID();
        String sendingTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String confirmingTraceId = "0af7651916cd43dd8448eb211c80319c";
        doAnswer(call -> {
                    traceIdSeenBy.put("post-" + call.getArgument(0), currentTraceId());
                    return null;
                })
                .when(ledgerFunds)
                .postTransfer(anyString(), any(), any(), any(Money.class));
        UUID transferId = UUID.fromString(sendTransfer(sender, sendingTraceId));
        await().atMost(Duration.ofSeconds(10)).until(() -> "SCREENING".equals(statusOf(transferId)));
        fraudResults.applyScreeningResult(new ScreeningResult(
                UUID.randomUUID(),
                transferId,
                ScreeningDecision.FLAGGED,
                new BigDecimal("0.9000"),
                List.of("VELOCITY")));
        await().atMost(Duration.ofSeconds(10)).until(() -> "BLOCKED".equals(statusOf(transferId)));

        HttpResponse<String> response = post(
                sender,
                "/v1/transfers/" + transferId + ":confirm",
                confirmingTraceId,
                "{\"verificationToken\": \"test-verification-code\"}");

        assertThat(response.statusCode()).isEqualTo(202);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(traceIdSeenBy).containsEntry("post-" + transferId, confirmingTraceId));
    }

    /** "none" when the calling thread carries no trace. */
    private String currentTraceId() {
        return tracer.currentSpan() == null
                ? "none"
                : tracer.currentSpan().context().traceId();
    }

    private String statusOf(UUID transferId) {
        return jdbc.queryForObject("select status from transfers where id = ?", String.class, transferId);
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
