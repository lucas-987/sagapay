package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferFlagged;
import dev.treyer.sagapay.fraud.config.OutboxProperties;
import dev.treyer.sagapay.fraud.domain.FraudCase;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.domain.SenderActivity;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class FraudPostgresAdaptersTest {

    private static final UUID EVENT = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RECIPIENT = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private JdbcClient jdbc() {
        return JdbcClient.create(jdbcTemplate);
    }

    @Test
    void anEventSeenForTheFirstTimeIsRecorded() {
        boolean first = new TransferEventIdempotencyPostgresAdapter(jdbc()).tryMarkProcessed(EVENT, "fraud-screening");

        assertThat(first).isTrue();
        assertThat(jdbcTemplate.queryForList("select event_id, consumer from processed_events"))
                .containsExactly(Map.of("event_id", EVENT, "consumer", "fraud-screening"));
    }

    @Test
    void anEventSeenAgainIsReportedAsDuplicateAndRecordedOnce() {
        TransferEventIdempotencyPostgresAdapter adapter = new TransferEventIdempotencyPostgresAdapter(jdbc());
        adapter.tryMarkProcessed(EVENT, "fraud-screening");

        boolean second = adapter.tryMarkProcessed(EVENT, "fraud-screening");

        assertThat(second).isFalse();
        assertThat(jdbcTemplate.queryForObject("select count(*) from processed_events", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void aFraudCaseIsStoredOpenWithItsScoreReasonsAndSnapshot() {
        new FraudCasePostgresAdapter(jdbc(), jsonMapper)
                .initiate(new FraudCase(
                        TRANSFER,
                        SENDER,
                        Money.newInstance("500.00", "EUR"),
                        new BigDecimal("0.70"),
                        List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                        new SenderActivity(3, Set.of(RECIPIENT))));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select transfer_id, sender_id, amount, currency, score, array_to_string(reasons, ',') as reasons,"
                        + " status, transfer_outcome, velocity_snapshot::text as snapshot, decided_at"
                        + " from fraud_cases");
        assertThat(row.get("transfer_id")).isEqualTo(TRANSFER);
        assertThat(row.get("sender_id")).isEqualTo(SENDER);
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("500");
        assertThat(row.get("currency")).isEqualTo("EUR");
        assertThat((BigDecimal) row.get("score")).isEqualByComparingTo("0.70");
        assertThat(row.get("reasons")).isEqualTo("NEW_RECIPIENT,AMOUNT_ROUND");
        assertThat(row.get("status")).isEqualTo("OPEN");
        assertThat(row.get("transfer_outcome")).isNull();
        assertThat(row.get("decided_at")).isNull();
        assertThat(jsonMapper.readTree((String) row.get("snapshot")))
                .isEqualTo(jsonMapper.readTree("{\"transfersInWindow\":3,\"recentRecipientCount\":1}"));
    }

    private static final byte[] ENCODED = {0, 0, 0, 0, 7, 42};

    private FraudResultPostgresAdapter resultAdapter(Tracer tracer, int maxPayloadBytes) {
        AvroEventEncoder encoder = mock(AvroEventEncoder.class);
        when(encoder.encode(any())).thenReturn(ENCODED.clone());
        return new FraudResultPostgresAdapter(jdbc(), encoder, tracer, new OutboxProperties(500, 100, maxPayloadBytes));
    }

    private static TransferFlagged flaggedResult() {
        return new TransferFlagged(
                TRANSFER,
                SENDER,
                new BigDecimal("0.70"),
                List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                "rules-v1",
                Instant.parse("2026-03-01T10:15:30Z"));
    }

    @Test
    void aFraudResultIsStoredUnpublishedAsItsEncodedRecordUnderItsType() {
        resultAdapter(mock(Tracer.class), 65536).enqueue(flaggedResult());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select id, aggregate_type, aggregate_id, event_type, payload, traceparent, published_at from outbox");
        // The id is drawn at random: only its presence is checked.
        assertThat(row.get("id")).isNotNull();
        assertThat(row.get("aggregate_type")).isEqualTo("Transfer");
        assertThat(row.get("aggregate_id")).isEqualTo(TRANSFER);
        assertThat(row.get("event_type")).isEqualTo("TransferFlagged.v1");
        assertThat((byte[]) row.get("payload")).isEqualTo(ENCODED);
        assertThat(row.get("traceparent")).isNull();
        assertThat(row.get("published_at")).isNull();
    }

    @Test
    void aFraudResultOfExactlyTheSizeLimitIsStored() {
        resultAdapter(mock(Tracer.class), ENCODED.length).enqueue(flaggedResult());

        assertThat(jdbcTemplate.queryForObject("select count(*) from outbox", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void aFraudResultOneByteOverTheSizeLimitIsRefusedAndNotStored() {
        FraudResultPostgresAdapter adapter = resultAdapter(mock(Tracer.class), ENCODED.length - 1);

        assertThatThrownBy(() -> adapter.enqueue(flaggedResult()))
                .isExactlyInstanceOf(FraudResultPayloadTooLargeException.class)
                .hasMessage("TransferFlagged.v1 is 6 bytes long, over the limit of 5");
        assertThat(jdbcTemplate.queryForObject("select count(*) from outbox", Integer.class))
                .isZero();
    }

    @Test
    void aFraudResultWrittenInASpanStoresTheTraceparentOfThatSpan() {
        Tracer tracer = mock(Tracer.class);
        Span span = mock(Span.class);
        TraceContext context = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");
        when(context.spanId()).thenReturn("00f067aa0ba902b7");
        when(context.sampled()).thenReturn(true);

        resultAdapter(tracer, 65536).enqueue(flaggedResult());

        assertThat(jdbcTemplate.queryForObject("select traceparent from outbox", String.class))
                .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    @Test
    void aFraudResultWrittenUnderATracerThatRecordsNothingStoresNoTraceparent() {
        Tracer tracer = mock(Tracer.class);
        when(tracer.currentSpan()).thenReturn(Span.NOOP);

        resultAdapter(tracer, 65536).enqueue(flaggedResult());

        assertThat(jdbcTemplate.queryForObject("select traceparent from outbox", String.class))
                .isNull();
    }
}
