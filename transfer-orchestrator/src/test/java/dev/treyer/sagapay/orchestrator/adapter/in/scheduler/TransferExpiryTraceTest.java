package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.RecordingSpanProcessor;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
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
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

/** The expiry job fails each overdue transfer in a trace of its own, whatever the trace of the run. */
@SpringBootTest
@AutoConfigureTracing
@ExtendWith(OutputCaptureExtension.class)
@Import({TestcontainersConfiguration.class, TransferExpiryTraceTest.Recording.class})
// Only the explicit calls may run the jobs.
@TestPropertySource(properties = {"saga.expiry.interval-ms=3600000", "saga.resumption.interval-ms=3600000"})
class TransferExpiryTraceTest {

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
    private TransferExpiryJob expiryJob;

    @Autowired
    private Tracer tracer;

    @Autowired
    private RecordingSpanProcessor spans;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private LedgerFundsPort ledgerFunds;

    /** The trace the code saw when the mocked release was called, by transfer id. */
    private final Map<String, String> traceIdOfRelease = new ConcurrentHashMap<>();

    @BeforeEach
    void cleanSlateWithALedgerThatReleases() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        traceIdOfRelease.clear();
        doAnswer(call -> {
                    traceIdOfRelease.put(
                            call.getArgument(0), tracer.currentSpan().context().traceId());
                    return null;
                })
                .when(ledgerFunds)
                .releaseReservation(anyString(), any());
    }

    private UUID overdueScreeningTransfer() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                insert into transfers (id, idempotency_key, sender_id, sender_account_id,
                    recipient_id, recipient_account_id, amount, currency, status, reservation_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'SCREENING', ?)
                """,
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                UUID.randomUUID());
        jdbcTemplate.update(
                "insert into saga_steps (transfer_id, step, outcome, deadline)"
                        + " values (?, 'SCREEN', 'RETRY', now() - interval '1 second')",
                id);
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

    private List<SpanData> expiriesOf(UUID transferId) {
        return spans.endedSpans().stream()
                .filter(span ->
                        transferId.toString().equals(span.getAttributes().get(TRANSFER_ID)))
                .toList();
    }

    @Test
    @DisplayName("Two transfers expired in one run are expired in two distinct traces, each with its transfer id")
    void twoTransfersExpiredInOneRunHaveTwoDistinctTraces() {
        UUID first = overdueScreeningTransfer();
        UUID second = overdueScreeningTransfer();

        Span run = runOf(expiryJob::expireOverdueTransfers);

        assertThat(expiriesOf(first)).singleElement().satisfies(expiry -> {
            assertThat(expiry.getName()).isEqualTo("transfer-expiry");
            assertThat(expiry.getParentSpanContext().isValid()).isFalse();
            assertThat(expiry.getTraceId()).isNotEqualTo(run.context().traceId());
            assertThat(traceIdOfRelease).containsEntry(first.toString(), expiry.getTraceId());
        });
        assertThat(expiriesOf(second)).singleElement().satisfies(expiry -> {
            assertThat(expiry.getName()).isEqualTo("transfer-expiry");
            assertThat(expiry.getParentSpanContext().isValid()).isFalse();
            assertThat(expiry.getTraceId())
                    .isNotEqualTo(run.context().traceId())
                    .isNotEqualTo(expiriesOf(first).getFirst().getTraceId());
            assertThat(traceIdOfRelease).containsEntry(second.toString(), expiry.getTraceId());
        });
    }

    @Test
    @DisplayName("The failure line of an expired transfer carries the id of its trace")
    void theFailureLineOfAnExpiredTransferCarriesTheIdOfItsTrace(CapturedOutput output) {
        UUID overdue = overdueScreeningTransfer();

        runOf(expiryJob::expireOverdueTransfers);

        String expiryTraceId = expiriesOf(overdue).getFirst().getTraceId();
        assertThat(output.getOut().split("\n"))
                .filteredOn(line -> line.startsWith("{")
                        && line.contains("overdue transfer failed")
                        && line.contains(overdue.toString()))
                .singleElement()
                .satisfies(line -> assertThat(JSON.readTree(line).get("traceId").asString())
                        .isEqualTo(expiryTraceId));
    }
}
