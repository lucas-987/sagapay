package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.common.event.TransferEventType;
import dev.treyer.sagapay.orchestrator.application.port.in.RelayTransferEventUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.Map;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Reads the orchestrator's own topic. Each instance reads it in a group of its own, from the latest
 * offset: every instance sees every event, and none replays what was published before it started.
 */
@Component
public class ActivityStreamListener {

    private static final Logger log = LoggerFactory.getLogger(ActivityStreamListener.class);

    /** The other events of the topic are not the stream's: they are ignored without a warning. */
    private static final Map<String, TransferEvent.Outcome> OUTCOMES = Map.of(
            TransferEventType.TRANSFER_POSTED.cloudEventType(), TransferEvent.Outcome.POSTED,
            TransferEventType.TRANSFER_BLOCKED.cloudEventType(), TransferEvent.Outcome.BLOCKED,
            TransferEventType.TRANSFER_FAILED.cloudEventType(), TransferEvent.Outcome.FAILED);

    private static final String KAFKA_TOPIC_LOG_FIELD = "messaging.destination.name";
    private static final String KAFKA_PARTITION_LOG_FIELD = "messaging.destination.partition.id";
    private static final String KAFKA_OFFSET_LOG_FIELD = "messaging.kafka.offset";
    private static final String SKIPPED_RECORD_REASON_LOG_FIELD = "reason";

    private final RelayTransferEventUseCase relayTransferEvent;
    private final JsonMapper jsonMapper;

    public ActivityStreamListener(RelayTransferEventUseCase relayTransferEvent, JsonMapper jsonMapper) {
        this.relayTransferEvent = relayTransferEvent;
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(
            topics = "${kafka.topics.transfers}",
            groupId = "orchestrator-activity-#{T(java.util.UUID).randomUUID()}",
            containerFactory = "activityStreamListenerContainerFactory",
            properties = "auto.offset.reset=latest")
    public void onTransferEvent(ConsumerRecord<String, String> record) {
        TransferEventMessage message;
        try {
            message = record.value() == null ? null : jsonMapper.readValue(record.value(), TransferEventMessage.class);
        } catch (JacksonException e) {
            skip(record, "record is not readable", e);
            return;
        }
        if (message == null) {
            skip(record, record.value() == null ? "record has no value" : "record is not an event", null);
            return;
        }
        TransferEventMessage.Payload data = message.data();
        if (message.id() == null
                || message.type() == null
                || data == null
                || data.transferId() == null
                || data.senderId() == null
                || data.recipientId() == null
                || data.amount() == null
                || data.currency() == null) {
            skip(record, "record lacks a field the stream needs", null);
            return;
        }
        TransferEvent.Outcome outcome = OUTCOMES.get(message.type());
        if (outcome == null) {
            return;
        }
        if (isMissingOutcomeField(outcome, data)) {
            skip(record, "record lacks a field the stream needs", null);
            return;
        }
        BigDecimal amount;
        TransferFailureReason reason;
        try {
            amount = new BigDecimal(data.amount());
            reason = outcome == TransferEvent.Outcome.FAILED ? TransferFailureReason.valueOf(data.reason()) : null;
        } catch (IllegalArgumentException e) {
            // A NumberFormatException is an IllegalArgumentException: one catch covers both values.
            skip(record, "record has a value the stream cannot read", e);
            return;
        }
        relayTransferEvent.relayTransferEvent(new TransferEvent(
                message.id(),
                outcome,
                data.transferId(),
                data.senderId(),
                data.recipientId(),
                amount,
                data.currency(),
                reason,
                outcome == TransferEvent.Outcome.BLOCKED ? data.confirmationDeadline() : null));
    }

    /** The field {@code events.asyncapi.yaml} requires on top of the shared payload, for its outcome. */
    private static boolean isMissingOutcomeField(TransferEvent.Outcome outcome, TransferEventMessage.Payload data) {
        return switch (outcome) {
            case POSTED -> false;
            case BLOCKED -> data.confirmationDeadline() == null;
            case FAILED -> data.reason() == null;
        };
    }

    /** A null cause is ignored by the logger. */
    private static void skip(ConsumerRecord<String, String> record, String reason, Exception cause) {
        log.warn(
                "activity stream skipped a record",
                kv(KAFKA_TOPIC_LOG_FIELD, record.topic()),
                kv(KAFKA_PARTITION_LOG_FIELD, record.partition()),
                kv(KAFKA_OFFSET_LOG_FIELD, record.offset()),
                kv(SKIPPED_RECORD_REASON_LOG_FIELD, reason),
                cause);
    }
}
