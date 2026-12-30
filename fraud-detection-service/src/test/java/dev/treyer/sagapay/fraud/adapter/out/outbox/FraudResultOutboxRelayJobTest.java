package dev.treyer.sagapay.fraud.adapter.out.outbox;

import dev.treyer.sagapay.fraud.FraudResultsTopic;
import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

// The poll interval is an hour (the first run waits one interval too) so that the scheduled run
// never competes with the explicit drain() calls below.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "outbox.poll-interval-ms=3600000")
class FraudResultOutboxRelayJobTest {

    @Autowired
    private FraudResultOutboxRelayJob relay;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    private MeterRegistry meters;

    // Raw: the bean is declared as KafkaTemplate<?, ?>, which a parameterised field does not match.
    @SuppressWarnings("rawtypes")
    @MockitoSpyBean
    private KafkaTemplate kafka;

    // The outbox is shared by the tests of this class: start each one with nothing left to send.
    @BeforeEach
    void startWithAnEmptyOutbox() {
        jdbc.update("delete from outbox_quarantine");
        jdbc.update("update outbox set published_at = now() where published_at is null");
    }

    private static final OffsetDateTime T0 = OffsetDateTime.of(2026, 3, 1, 10, 0, 0, 0, ZoneOffset.UTC);

    private static final byte[] PAYLOAD = {0, 0, 0, 0, 7, 42};

    private UUID insertRowCreatedAt(OffsetDateTime createdAt, UUID transfer) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into outbox (id, aggregate_type, aggregate_id, event_type, payload, created_at)"
                        + " values (?, 'Transfer', ?, 'TransferCleared.v1', ?, ?)",
                id,
                transfer,
                PAYLOAD,
                createdAt);
        return id;
    }

    private static ProducerRecord<String, byte[]> recordKeyedBy(UUID transfer) {
        return argThat((ProducerRecord<String, byte[]> r) -> transfer.toString().equals(r.key()));
    }

    private UUID insertRow(UUID transfer) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into outbox (id, aggregate_type, aggregate_id, event_type, payload)"
                        + " values (?, 'Transfer', ?, 'TransferCleared.v1', ?)",
                id,
                transfer,
                PAYLOAD);
        return id;
    }

    private static String idOf(ConsumerRecord<String, byte[]> record) {
        return new String(record.headers().lastHeader("ce_id").value(), StandardCharsets.UTF_8);
    }

    private void insertResult(UUID transfer, @Nullable String traceparent) {
        jdbc.update(
                "insert into outbox (id, aggregate_type, aggregate_id, event_type, payload, traceparent)"
                        + " values (?, 'Transfer', ?, 'TransferCleared.v1', ?, ?)",
                UUID.randomUUID(),
                transfer,
                PAYLOAD,
                traceparent);
    }

    private String publishedTraceparentOf(UUID transfer, @Nullable String traceparent) {
        insertResult(transfer, traceparent);
        relay.drain();
        List<ConsumerRecord<String, byte[]>> records = recordsOf(transfer);
        assertThat(records).hasSize(1);
        return new String(records.get(0).headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("A result stored in a trace is published in a child span of that trace")
    void aResultStoredInATraceIsPublishedInAChildSpanOfThatTrace() {
        String traceparent =
                publishedTraceparentOf(UUID.randomUUID(), "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

        assertThat(traceparent).matches("00-4bf92f3577b34da6a3ce929d0e0e4736-(?!00f067aa0ba902b7)[0-9a-f]{16}-01");
    }

    @Test
    @DisplayName("A result stored without a trace is published in a new trace")
    void aResultStoredWithoutATraceIsPublishedInANewTrace() {
        assertThat(publishedTraceparentOf(UUID.randomUUID(), null)).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
    }

    @Test
    @DisplayName("The table refuses a malformed traceparent")
    void theTableRefusesAMalformedTraceparent() {
        assertThatThrownBy(() -> insertResult(UUID.randomUUID(), "not-a-traceparent"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private List<ConsumerRecord<String, byte[]>> recordsOf(UUID transfer) {
        return FraudResultsTopic.recordsKeyedBy(consumerFactory, transfer.toString());
    }

    private boolean isPublished(UUID rowId) {
        return jdbc.queryForObject("select published_at is not null from outbox where id = ?", Boolean.class, rowId);
    }

    @Test
    @Tag("M3-S19")
    @DisplayName("A fraud result republished after a crash keeps its identity")
    void aResultPublishedTwiceKeepsTheIdentityOfItsRow() {
        UUID transfer = UUID.randomUUID();
        UUID rowId = insertRow(transfer);
        relay.drain();
        jdbc.update("update outbox set published_at = null where id = ?", rowId);

        relay.drain();

        assertThat(recordsOf(transfer).stream().map(r -> idOf(r))).containsExactly(rowId.toString(), rowId.toString());
        assertThat(isPublished(rowId)).isTrue();
    }

    @Test
    void theTraceContextTravelsInATraceparentHeader() {
        UUID transfer = UUID.randomUUID();
        insertRow(transfer);

        relay.drain();

        ConsumerRecord<String, byte[]> record = recordsOf(transfer).getFirst();
        String traceparent =
                new String(record.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8);
        assertThat(traceparent).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
        assertThat(record.value()).isEqualTo(PAYLOAD);
    }

    @Test
    void aRowAlreadyPublishedIsNotPublishedAgain() {
        UUID transfer = UUID.randomUUID();
        insertRow(transfer);
        relay.drain();

        relay.drain();

        assertThat(recordsOf(transfer)).hasSize(1);
    }

    @Test
    void aDrainWithNothingToSendSendsNothing() {
        relay.drain();

        verify(kafka, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aDrainSendsAtMostOneHundredRowsAndTheNextOneTakesTheRest() {
        jdbc.update("""
                insert into outbox (aggregate_type, aggregate_id, event_type, payload, created_at)
                select 'Transfer', gen_random_uuid(), 'TransferCleared.v1', ''::bytea,
                       timestamptz '2026-04-01 10:00:00+00' + n * interval '1 second'
                from generate_series(1, 101) n
                """);

        relay.drain();

        assertThat(jdbc.queryForObject(
                        "select count(*) from outbox where published_at is not null and created_at between timestamptz '2026-04-01 00:00:00+00' and timestamptz '2026-04-02 00:00:00+00'",
                        Integer.class))
                .isEqualTo(100);
        assertThat(jdbc.queryForList(
                        "select to_char(created_at at time zone 'UTC', 'HH24:MI:SS') from outbox where published_at is null",
                        String.class))
                .containsExactly("10:01:41");

        relay.drain();

        assertThat(jdbc.queryForObject("select count(*) from outbox where published_at is null", Integer.class))
                .isZero();
    }

    @Test
    void rowsAreSentOldestFirst() {
        UUID oldest = UUID.randomUUID();
        UUID middle = UUID.randomUUID();
        UUID newest = UUID.randomUUID();
        insertRowCreatedAt(T0.plusSeconds(2), middle);
        insertRowCreatedAt(T0.plusSeconds(3), newest);
        insertRowCreatedAt(T0.plusSeconds(1), oldest);

        relay.drain();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka, times(3)).send(sent.capture());
        assertThat(sent.getAllValues().stream().map(ProducerRecord::key))
                .containsExactly(oldest.toString(), middle.toString(), newest.toString());
    }

    @Test
    @Tag("M3-S53")
    @DisplayName("A Kafka outage quarantines nothing in the fraud service and keeps the order")
    void aFailedSendKeepsTheRowsAlreadySentAndTheNextDrainResumesAtTheFailedOne() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID firstRow = insertRowCreatedAt(T0, first);
        UUID secondRow = insertRowCreatedAt(T0.plusSeconds(1), second);
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")))
                .doCallRealMethod()
                .when(kafka)
                .send(recordKeyedBy(second));

        relay.drain();

        assertThat(isPublished(firstRow)).isTrue();
        assertThat(isPublished(secondRow)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from outbox_quarantine", Integer.class))
                .isZero();

        relay.drain();

        assertThat(isPublished(secondRow)).isTrue();
        assertThat(recordsOf(first)).hasSize(1);
        assertThat(recordsOf(second)).hasSize(1);
    }

    @Test
    void aQuarantinedKeyStaysOutOfTheQueriesAndTheMetricsCountIt() {
        UUID stuck = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID stuckRow = insertRowCreatedAt(T0, stuck);
        UUID otherRow = insertRowCreatedAt(T0.plusSeconds(1), other);
        doReturn(CompletableFuture.failedFuture(new RecordTooLargeException("too large")))
                .when(kafka)
                .send(recordKeyedBy(stuck));

        relay.drain();
        relay.drain();

        assertThat(isPublished(stuckRow)).isFalse();
        assertThat(isPublished(otherRow)).isTrue();
        assertThat(jdbc.queryForObject(
                        "select outbox_id from outbox_quarantine where aggregate_id = ?", UUID.class, stuck))
                .isEqualTo(stuckRow);
        verify(kafka, times(1)).send(recordKeyedBy(stuck));
        assertThat(meters.get("outbox.quarantined.keys").gauge().value()).isEqualTo(1);
        assertThat(meters.get("outbox.oldest.unpublished.age").gauge().value()).isZero();
    }

    @Test
    @Tag("M3-S54")
    @DisplayName("A key released from quarantine publishes in order")
    void aKeyDeletedFromTheQuarantinePublishesItsRowsInOrder() {
        UUID key = UUID.randomUUID();
        UUID firstRow = insertRowCreatedAt(T0, key);
        UUID secondRow = insertRowCreatedAt(T0.plusSeconds(1), key);
        doReturn(CompletableFuture.failedFuture(new RecordTooLargeException("too large")))
                .doCallRealMethod()
                .when(kafka)
                .send(recordKeyedBy(key));
        relay.drain();

        jdbc.update("delete from outbox_quarantine where aggregate_id = ?", key);
        relay.drain();

        assertThat(recordsOf(key).stream().map(r -> idOf(r)))
                .containsExactly(firstRow.toString(), secondRow.toString());
    }

    @Test
    void theAgeOfTheOutboxIsThatOfItsOldestUnpublishedRow() {
        insertRowCreatedAt(OffsetDateTime.now(ZoneOffset.UTC).minusHours(1), UUID.randomUUID());

        assertThat(meters.get("outbox.oldest.unpublished.age").gauge().value()).isGreaterThanOrEqualTo(3600);
    }

    @Test
    @Tag("M3-S55")
    @DisplayName("Only one fraud service instance publishes at a time")
    void aDrainWhileAnotherOnePublishesLeavesEverythingToItWithoutWaiting() throws Exception {
        UUID[] transfers = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        for (int i = 0; i < transfers.length; i++) {
            insertRowCreatedAt(T0.plusSeconds(i), transfers[i]);
        }
        // The first drain holds the lock while its first send waits for the second drain to finish.
        CountDownLatch firstIsSending = new CountDownLatch(1);
        CountDownLatch secondIsDone = new CountDownLatch(1);
        doAnswer(invocation -> {
                    firstIsSending.countDown();
                    secondIsDone.await(60, TimeUnit.SECONDS);
                    return invocation.callRealMethod();
                })
                .doCallRealMethod()
                .when(kafka)
                .send(any(ProducerRecord.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(relay::drain);
            assertThat(firstIsSending.await(60, TimeUnit.SECONDS)).isTrue();

            Future<?> second = pool.submit(relay::drain);

            assertThatCode(() -> second.get(30, TimeUnit.SECONDS)).doesNotThrowAnyException();
            secondIsDone.countDown();
            first.get(60, TimeUnit.SECONDS);
        } finally {
            secondIsDone.countDown();
            pool.shutdown();
        }

        for (UUID transfer : transfers) {
            assertThat(recordsOf(transfer)).hasSize(1);
        }
    }
}
