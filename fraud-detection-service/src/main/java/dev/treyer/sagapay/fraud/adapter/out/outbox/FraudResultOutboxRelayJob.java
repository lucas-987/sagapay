package dev.treyer.sagapay.fraud.adapter.out.outbox;

import dev.treyer.sagapay.common.event.CloudEvent;
import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.fraud.config.OutboxProperties;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * One instance publishes at a time, hence the lock: two at once could send the events of a key out
 * of order. A run stops at a temporary failure, so that the rows already sent stay marked and those
 * after it keep their order; a permanent one sets its key aside, and the other keys go on.
 */
@Component
class FraudResultOutboxRelayJob {

    private static final Logger log = LoggerFactory.getLogger(FraudResultOutboxRelayJob.class);

    private static final String PUBLISH_SPAN = "outbox-publish";
    private static final String OUTBOX_ROW_ID_LOG_FIELD = "outbox.id";
    private static final String EVENT_TYPE_LOG_FIELD = "event.type";

    private final FraudResultOutboxTable outbox;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final Tracer tracer;
    private final int batchSize;
    private final String topic;

    FraudResultOutboxRelayJob(
            FraudResultOutboxTable outbox,
            KafkaTemplate<String, String> kafkaTemplate,
            JsonMapper jsonMapper,
            Tracer tracer,
            OutboxProperties properties,
            @Value("${kafka.topics.fraud-results}") String topic) {
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.tracer = tracer;
        this.batchSize = properties.batchSize();
        this.topic = topic;
    }

    // The first run waits one interval too, so that a test setting a long interval is the only caller.
    @Scheduled(
            fixedDelayString = "${outbox.poll-interval-ms:500}",
            initialDelayString = "${outbox.poll-interval-ms:500}")
    @Transactional
    public void drain() {
        if (!outbox.tryLockPublisher()) {
            return;
        }
        Set<UUID> quarantined = new HashSet<>();
        for (PublishableEvent message : outbox.listPublishable(batchSize)) {
            UUID key = message.aggregateId();
            if (quarantined.contains(key)) {
                continue;
            }
            try {
                publish(message);
            } catch (RuntimeException e) {
                Optional<Throwable> permanent = PermanentPublishFailure.causeOf(e);
                if (permanent.isEmpty()) {
                    log.warn(
                            "outbox publish failed, retrying on the next run",
                            kv(OUTBOX_ROW_ID_LOG_FIELD, message.id()),
                            kv(EVENT_TYPE_LOG_FIELD, message.eventType()),
                            e);
                    return;
                }
                log.error(
                        "outbox key quarantined",
                        kv(OUTBOX_ROW_ID_LOG_FIELD, message.id()),
                        kv(EVENT_TYPE_LOG_FIELD, message.eventType()),
                        e);
                outbox.quarantine(key, message.id(), permanent.get().toString());
                quarantined.add(key);
                continue;
            }
            outbox.markPublished(message.id());
        }
    }

    private void publish(PublishableEvent message) {
        CloudEvent<JsonNode> event = FraudResultEvents.cloudEventFromPublishableEvent(message, jsonMapper);

        // The header is built by hand from the span: it continues the trace stored with the row, which
        // is not the current one on this scheduler thread.
        Span span = startPublishSpan(message);
        try {
            TraceContext context = span.context();
            Traceparent traceparent = Traceparent.newInstance(
                    context.traceId(), context.spanId(), Boolean.TRUE.equals(context.sampled()));

            ProducerRecord<String, String> record =
                    new ProducerRecord<>(topic, message.aggregateId().toString(), jsonMapper.writeValueAsString(event));
            record.headers().add(Traceparent.HEADER_NAME, traceparent.header().getBytes(StandardCharsets.UTF_8));
            kafkaTemplate.send(record).join();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    /** A child of the trace stored with the row, or a new trace if the row has no readable one. */
    private Span startPublishSpan(PublishableEvent message) {
        Optional<Traceparent> stored = Traceparent.findInHeader(message.traceparent());
        if (stored.isEmpty()) {
            return tracer.nextSpan().name(PUBLISH_SPAN).start();
        }
        TraceContext parent = tracer.traceContextBuilder()
                .traceId(stored.get().traceId())
                .spanId(stored.get().spanId())
                .sampled(stored.get().isSampled())
                .build();
        return tracer.spanBuilder().setParent(parent).name(PUBLISH_SPAN).start();
    }
}
