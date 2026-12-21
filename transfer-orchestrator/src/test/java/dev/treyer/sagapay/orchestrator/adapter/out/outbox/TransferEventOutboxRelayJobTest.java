package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "outbox.poll-interval-ms=3600000")
class TransferEventOutboxRelayJobTest {

    @Autowired
    private TransferEventOutboxRelayJob relayJob;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MeterRegistry meters;

    // Not the bootstrap-servers property: @ServiceConnection bypasses it, so it
    // still holds the static default address.
    @Autowired
    private KafkaContainer kafkaContainer;

    private KafkaConsumer<String, String> consumer;

    @BeforeEach
    void setUp() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaContainer.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-relay-job-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        consumer = new KafkaConsumer<>(props);
        consumer.subscribe(List.of("payments.transfers"));
        awaitAssignment();
    }

    /** Joining a group on a fresh broker can take longer than the polling window of a test: the
     * test starts once the consumer is assigned, so that the window only waits for the records. */
    private void awaitAssignment() {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (consumer.assignment().isEmpty() && System.nanoTime() < deadline) {
            consumer.poll(Duration.ofMillis(100));
        }
        assertThat(consumer.assignment()).isNotEmpty();
    }

    @AfterEach
    void tearDown() {
        consumer.close();
    }

    private UUID newUnpublishedRow(UUID senderId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload)"
                        + " values (?, 'Transfer', ?, ?, 'TransferInitiated', cast(? as jsonb))",
                id,
                UUID.randomUUID(),
                senderId.toString(),
                "{\"senderId\":\"" + senderId + "\"}");
        return id;
    }

    private UUID newUnpublishedRowWithTraceparent(UUID senderId, @Nullable String traceparent) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload, traceparent)"
                        + " values (?, 'Transfer', ?, ?, 'TransferInitiated', cast(? as jsonb), ?)",
                id,
                UUID.randomUUID(),
                senderId.toString(),
                "{\"senderId\":\"" + senderId + "\"}",
                traceparent);
        return id;
    }

    private String publishedTraceparentOf(UUID senderId) {
        relayJob.drain();
        List<ConsumerRecord<String, String>> found = pollFor(Set.of(senderId.toString()), Duration.ofSeconds(15));
        assertThat(found).hasSize(1);
        return new String(found.get(0).headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8);
    }

    private boolean isPublished(UUID rowId) {
        return jdbcTemplate.queryForObject(
                "select published_at is not null from outbox where id = ?", Boolean.class, rowId);
    }

    /** Polls for the whole timeout: stopping at the expected count would hide a
     * late duplicate. Other tests' messages are filtered out by key. */
    private List<ConsumerRecord<String, String>> pollFor(Set<String> expectedKeys, Duration timeout) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
            for (ConsumerRecord<String, String> record : records) {
                if (expectedKeys.contains(record.key())) {
                    found.add(record);
                }
            }
        }
        return found;
    }

    @Test
    void drainPublishesAnUnpublishedRowAndMarksItPublished() {
        UUID senderId = UUID.randomUUID();
        UUID rowId = newUnpublishedRow(senderId);

        relayJob.drain();

        List<ConsumerRecord<String, String>> found = pollFor(Set.of(senderId.toString()), Duration.ofSeconds(15));
        assertThat(found).hasSize(1);
        assertThat(isPublished(rowId)).isTrue();
    }

    @Test
    void aRowIsPublishedAsACloudEventKeyedBySenderAboutItsTransfer() {
        UUID senderId = UUID.randomUUID();
        UUID transferId = UUID.randomUUID();
        UUID rowId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload)"
                        + " values (?, 'Transfer', ?, ?, 'FundsReserved', cast(? as jsonb))",
                rowId,
                transferId,
                senderId.toString(),
                "{\"senderId\":\"" + senderId + "\"}");

        relayJob.drain();

        ConsumerRecord<String, String> record =
                pollFor(Set.of(senderId.toString()), Duration.ofSeconds(15)).getFirst();
        ObjectNode event = (ObjectNode) jsonMapper.readTree(record.value());
        // The envelope time is drawn at each publish: it is the only field left out of the comparison.
        assertThat(event.remove("time")).isNotNull();
        assertThat(event)
                .isEqualTo(jsonMapper.readTree(
                        "{\"id\":\"%s\",\"source\":\"transfer-orchestrator\",\"type\":\"FundsReserved.v1\",\"subject\":\"%s\",\"traceparent\":null,\"data\":{\"senderId\":\"%s\"}}"
                                .formatted(rowId, transferId, senderId)));
    }

    @Test
    void drainPropagatesANonEmptyTraceparentAsAKafkaHeaderNotInThePayload() {
        UUID senderId = UUID.randomUUID();
        newUnpublishedRow(senderId);

        relayJob.drain();

        List<ConsumerRecord<String, String>> found = pollFor(Set.of(senderId.toString()), Duration.ofSeconds(15));
        ConsumerRecord<String, String> record = found.get(0);
        Header traceparent = record.headers().lastHeader("traceparent");

        assertThat(traceparent).isNotNull();
        assertThat(new String(traceparent.value(), StandardCharsets.UTF_8)).isNotBlank();
        // A transport header, not a payload field.
        assertThat(record.value()).doesNotContain("\"data\":{\"traceparent\"");
    }

    @Tag("M3-S20")
    @DisplayName("A transfer event republished after a crash keeps its identity")
    @Test
    void aRowPublishedTwiceCarriesTheSameCloudEventIdEqualToTheRowId() {
        UUID senderId = UUID.randomUUID();
        UUID rowId = newUnpublishedRow(senderId);

        relayJob.drain();
        jdbcTemplate.update("update outbox set published_at = null where id = ?", rowId);
        relayJob.drain();

        List<ConsumerRecord<String, String>> found = pollFor(Set.of(senderId.toString()), Duration.ofSeconds(15));
        assertThat(found).hasSize(2);
        assertThat(found)
                .allSatisfy(record -> assertThat(
                                jsonMapper.readTree(record.value()).get("id").asString())
                        .isEqualTo(rowId.toString()));
    }

    @Test
    void concurrentDrainsPublishEachRowExactlyOnce() throws Exception {
        Set<String> senderIds = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            UUID senderId = UUID.randomUUID();
            senderIds.add(senderId.toString());
            newUnpublishedRow(senderId);
        }

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = new ArrayList<>();
            futures.add(pool.submit(relayJob::drain));
            futures.add(pool.submit(relayJob::drain));
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }

        List<ConsumerRecord<String, String>> found = pollFor(senderIds, Duration.ofSeconds(20));
        // Records, not distinct keys, so a duplicate publish is caught.
        assertThat(found).hasSize(senderIds.size());
    }

    @Test
    @Tag("M3-S58")
    @DisplayName("Only one transfer orchestrator instance publishes at a time")
    void nothingIsPublishedWhileAnotherInstanceHoldsThePublisherLock() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID rowId;
        try (Connection otherInstance = dataSource.getConnection()) {
            otherInstance.setAutoCommit(false);
            try (Statement statement = otherInstance.createStatement()) {
                statement.execute("select pg_advisory_xact_lock(1)");
            }
            rowId = newUnpublishedRow(senderId);

            relayJob.drain();

            assertThat(isPublished(rowId)).isFalse();
            otherInstance.rollback();
        }

        relayJob.drain();

        assertThat(pollFor(Set.of(senderId.toString()), Duration.ofSeconds(10))).hasSize(1);
    }

    @Test
    void theGaugesGiveTheAgeOfTheOldestPublishableRowAndTheNumberOfQuarantinedKeys() {
        // The outbox is shared by the tests of this class, and both gauges count every row.
        jdbcTemplate.update("delete from outbox_quarantine");
        jdbcTemplate.update("update outbox set published_at = now() where published_at is null");
        UUID senderId = UUID.randomUUID();
        UUID rowId = newUnpublishedRow(senderId);
        jdbcTemplate.update("update outbox set created_at = now() - interval '1 hour' where id = ?", rowId);

        assertThat(meters.get("outbox.oldest.unpublished.age").gauge().value()).isBetween(3600.0, 3660.0);
        assertThat(meters.get("outbox.quarantined.keys").gauge().value()).isZero();

        jdbcTemplate.update(
                "insert into outbox_quarantine (partition_key, outbox_id, reason) values (?, ?, 'too large')",
                senderId.toString(),
                rowId);

        assertThat(meters.get("outbox.oldest.unpublished.age").gauge().value()).isZero();
        assertThat(meters.get("outbox.quarantined.keys").gauge().value()).isEqualTo(1);
    }

    @Test
    void aRowStoredInATraceIsPublishedInAChildSpanOfThatTrace() {
        UUID senderId = UUID.randomUUID();
        newUnpublishedRowWithTraceparent(senderId, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

        String traceparent = publishedTraceparentOf(senderId);

        assertThat(traceparent).matches("00-4bf92f3577b34da6a3ce929d0e0e4736-(?!00f067aa0ba902b7)[0-9a-f]{16}-01");
    }

    @Test
    void aRowWithoutAStoredTraceIsPublishedInANewTrace() {
        UUID senderId = UUID.randomUUID();
        newUnpublishedRowWithTraceparent(senderId, null);

        assertThat(publishedTraceparentOf(senderId)).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
    }

    @Test
    void theTableRefusesAMalformedTraceparent() {
        UUID senderId = UUID.randomUUID();

        assertThatThrownBy(() -> newUnpublishedRowWithTraceparent(senderId, "not-a-traceparent"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
