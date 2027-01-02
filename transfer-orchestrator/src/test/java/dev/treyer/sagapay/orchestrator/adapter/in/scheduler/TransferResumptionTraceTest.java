package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.RecordingSpanProcessor;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The resumption job retries each stuck transfer in a trace of its own, whatever the trace of the run. */
@SpringBootTest
@AutoConfigureTracing
@ExtendWith(OutputCaptureExtension.class)
@Import({TestcontainersConfiguration.class, TransferResumptionTraceTest.Recording.class})
// Only the explicit calls may run the job.
// A run that stops early is read with one call at a time, which fixes how many start.
@TestPropertySource(
        properties = {
            "saga.resumption.grace-period-ms=0",
            "saga.resumption.interval-ms=3600000",
            "saga.resumption.max-parallel-ledger-calls=1"
        })
class TransferResumptionTraceTest {

    private static final AttributeKey<String> TRANSFER_ID = AttributeKey.stringKey("transfer.id");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TestConfiguration(proxyBeanMethods = false)
    static class Recording {

        @Bean
        RecordingSpanProcessor recordingSpanProcessor() {
            return new RecordingSpanProcessor();
        }
    }

    @Autowired
    private TransferResumptionJob resumptionJob;

    @Autowired
    private Tracer tracer;

    @Autowired
    private RecordingSpanProcessor spans;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    /** The trace the code saw when the mocked ledger call was made, by transfer id. */
    private final Map<String, String> traceIdOfLedgerCall = new ConcurrentHashMap<>();

    @BeforeEach
    void cleanSlateWithALedgerThatReserves() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        traceIdOfLedgerCall.clear();
        when(ledgerFunds.reserveFunds(anyString(), any(), any(), any(Money.class)))
                .thenAnswer(call -> {
                    traceIdOfLedgerCall.put(
                            call.getArgument(0), tracer.currentSpan().context().traceId());
                    return new TransferReservationResult.Ok(
                            UUID.randomUUID(), Instant.now().plusSeconds(600));
                });
    }

    private UUID stuckInitiatedTransfer() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'INITIATED')
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR");
        return id;
    }

    /** The run stands for the scheduled run's own trace: the job is called inside it. */
    private Span runOf(Runnable job) {
        Span run = tracer.nextSpan().name("run").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(run)) {
            job.run();
        }
        run.end();
        return run;
    }

    private List<SpanData> retriesOf(UUID transferId) {
        return spans.endedSpans().stream()
                .filter(span ->
                        transferId.toString().equals(span.getAttributes().get(TRANSFER_ID)))
                .toList();
    }

    private List<JsonNode> logLinesOf(CapturedOutput output, UUID transferId) {
        List<JsonNode> lines = new ArrayList<>();
        for (String line : output.getOut().split("\n")) {
            if (line.startsWith("{") && line.contains(transferId.toString())) {
                lines.add(JSON.readTree(line));
            }
        }
        return lines;
    }

    @Test
    @DisplayName("Two transfers retried in one run are retried in two distinct traces, each with its transfer id")
    void twoTransfersRetriedInOneRunHaveTwoDistinctTraces() {
        UUID first = stuckInitiatedTransfer();
        UUID second = stuckInitiatedTransfer();

        Span run = runOf(resumptionJob::resumeStuckTransfers);

        SpanData ofFirst = retriesOf(first).getFirst();
        SpanData ofSecond = retriesOf(second).getFirst();
        assertThat(retriesOf(first)).hasSize(1);
        assertThat(retriesOf(second)).hasSize(1);
        assertThat(ofFirst.getTraceId())
                .isNotEqualTo(ofSecond.getTraceId())
                .isNotEqualTo(run.context().traceId());
        assertThat(ofSecond.getTraceId()).isNotEqualTo(run.context().traceId());
        assertThat(ofFirst.getName()).isEqualTo("transfer-resumption");
        assertThat(ofSecond.getName()).isEqualTo("transfer-resumption");
        assertThat(ofFirst.getParentSpanContext().isValid()).isFalse();
        assertThat(ofSecond.getParentSpanContext().isValid()).isFalse();
        assertThat(ofFirst.getStatus().getStatusCode()).isEqualTo(StatusCode.OK);
        assertThat(ofSecond.getStatus().getStatusCode()).isEqualTo(StatusCode.OK);
        assertThat(traceIdOfLedgerCall)
                .containsEntry(first.toString(), ofFirst.getTraceId())
                .containsEntry(second.toString(), ofSecond.getTraceId());
    }

    @Test
    @DisplayName("The log lines of a retried transfer carry the id of its trace, the run's summary line the run's")
    void logLinesCarryTheIdOfTheTraceTheyWereWrittenIn(CapturedOutput output) {
        UUID first = stuckInitiatedTransfer();
        UUID second = stuckInitiatedTransfer();

        Span run = runOf(resumptionJob::resumeStuckTransfers);

        for (UUID transferId : List.of(first, second)) {
            String retryTraceId = retriesOf(transferId).getFirst().getTraceId();
            assertThat(logLinesOf(output, transferId))
                    .isNotEmpty()
                    .allSatisfy(
                            line -> assertThat(line.get("traceId").asString()).isEqualTo(retryTraceId));
        }
        assertThat(output.getOut().split("\n"))
                .filteredOn(line -> line.contains("stuck transfers resumed"))
                .singleElement()
                .satisfies(line -> assertThat(JSON.readTree(line).get("traceId").asString())
                        .isEqualTo(run.context().traceId()));
    }

    @Test
    @DisplayName("A retry that ends with the ledger unavailable ends its trace in error, and the run stops early")
    void aRetryWithTheLedgerUnavailableEndsItsTraceInErrorAndTheRunStopsEarly(CapturedOutput output) {
        UUID first = stuckInitiatedTransfer();
        UUID second = stuckInitiatedTransfer();
        when(ledgerFunds.reserveFunds(anyString(), any(), any(), any(Money.class)))
                .thenThrow(new LedgerUnavailableException(new RuntimeException("deadline exceeded")));

        Span run = runOf(resumptionJob::resumeStuckTransfers);

        verify(ledgerFunds, times(1)).reserveFunds(anyString(), any(), any(), any(Money.class));
        List<SpanData> retries = new ArrayList<>(retriesOf(first));
        retries.addAll(retriesOf(second));
        assertThat(retries).singleElement().satisfies(retry -> {
            assertThat(retry.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(retry.getEvents()).extracting(EventData::getName).contains("exception");
        });
        assertThat(output.getOut().split("\n"))
                .filteredOn(line -> line.contains("ledger unavailable, resumption run stopped early"))
                .singleElement()
                .satisfies(line -> assertThat(JSON.readTree(line).get("traceId").asString())
                        .isEqualTo(run.context().traceId()));
    }

    @Test
    @DisplayName("A retry that fails with another error ends its trace in error, and the next transfers are retried")
    void aRetryThatFailsWithAnotherErrorEndsItsTraceInErrorAndTheNextTransfersAreRetried(CapturedOutput output) {
        UUID first = stuckInitiatedTransfer();
        UUID second = stuckInitiatedTransfer();
        when(ledgerFunds.reserveFunds(anyString(), any(), any(), any(Money.class)))
                .thenThrow(new IllegalStateException("boom"))
                .thenAnswer(call -> new TransferReservationResult.Ok(
                        UUID.randomUUID(), Instant.now().plusSeconds(600)));

        resumptionJob.resumeStuckTransfers();

        List<SpanData> retries = new ArrayList<>(retriesOf(first));
        retries.addAll(retriesOf(second));
        assertThat(retries).hasSize(2);
        assertThat(retries)
                .filteredOn(retry -> retry.getStatus().getStatusCode() == StatusCode.ERROR)
                .singleElement()
                .satisfies(failed -> assertThat(failed.getEvents())
                        .extracting(EventData::getName)
                        .contains("exception"));
        SpanData failed = retries.stream()
                .filter(retry -> retry.getStatus().getStatusCode() == StatusCode.ERROR)
                .findFirst()
                .orElseThrow();
        SpanData next =
                retries.stream().filter(retry -> retry != failed).findFirst().orElseThrow();
        assertThat(next.getStatus().getStatusCode()).isEqualTo(StatusCode.OK);
        assertThat(next.getTraceId()).isNotEqualTo(failed.getTraceId());
        UUID failedTransfer = UUID.fromString(failed.getAttributes().get(TRANSFER_ID));
        assertThat(logLinesOf(output, failedTransfer))
                .filteredOn(line -> line.get("message").asString().equals("stuck transfer could not be resumed"))
                .singleElement()
                .satisfies(line -> assertThat(line.get("traceId").asString()).isEqualTo(failed.getTraceId()));
    }
}
