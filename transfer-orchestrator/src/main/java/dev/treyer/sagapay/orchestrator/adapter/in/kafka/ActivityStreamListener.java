package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.common.event.SchemaRegistryUnavailableException;
import dev.treyer.sagapay.common.event.UnreadableEventException;
import dev.treyer.sagapay.orchestrator.application.LogFields;
import dev.treyer.sagapay.orchestrator.application.port.in.RelayTransferEventUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Reads the orchestrator's own topic. Each instance reads it in a group of its own, from the latest
 * offset: every instance sees every event, and none replays what was published before it started.
 */
@Component
public class ActivityStreamListener {

    private static final Logger log = LoggerFactory.getLogger(ActivityStreamListener.class);

    /**
     * The other types of the topic, and other versions of these, are not the stream's: they are
     * ignored without a warning, and their data is not decoded.
     */
    private static final Set<String> STREAMED_EVENT_TYPES = Set.of(
            CloudEventHeaders.getEventType(TransferPosted.getClassSchema()),
            CloudEventHeaders.getEventType(TransferBlocked.getClassSchema()),
            CloudEventHeaders.getEventType(TransferFailed.getClassSchema()));

    private static final String MISSING_FIELD = "record lacks a field the stream needs";

    private final RelayTransferEventUseCase relayTransferEvent;
    private final AvroEventDecoder decoder;

    public ActivityStreamListener(RelayTransferEventUseCase relayTransferEvent, AvroEventDecoder decoder) {
        this.relayTransferEvent = relayTransferEvent;
        this.decoder = decoder;
    }

    @KafkaListener(
            topics = "${kafka.topics.transfers}",
            groupId = "orchestrator-activity-#{T(java.util.UUID).randomUUID()}",
            containerFactory = "activityStreamListenerContainerFactory",
            properties = {
                "auto.offset.reset=latest",
                "value.deserializer=org.apache.kafka.common.serialization.ByteArrayDeserializer"
            })
    public void onTransferEvent(ConsumerRecord<String, byte[]> record) {
        if (record.value() == null) {
            skipRecord(record, "record has no value", null);
            return;
        }
        Optional<String> type = CloudEventHeaders.findHeaderValue(record.headers(), CloudEventHeaders.TYPE);
        if (type.isEmpty()) {
            skipRecord(record, MISSING_FIELD, null);
            return;
        }
        if (!STREAMED_EVENT_TYPES.contains(type.get())) {
            return;
        }
        Optional<String> id = CloudEventHeaders.findHeaderValue(record.headers(), CloudEventHeaders.ID);
        if (id.isEmpty()) {
            skipRecord(record, MISSING_FIELD, null);
            return;
        }
        SpecificRecord event;
        try {
            event = decoder.decode(record.value());
        } catch (UnreadableEventException | SchemaRegistryUnavailableException e) {
            skipRecord(record, "record is not readable", e);
            return;
        }
        if (!CloudEventHeaders.getEventType(event.getSchema()).equals(type.get())) {
            skipRecord(record, "record does not hold the event its type names", null);
            return;
        }
        if (isMissingOutcomeField(event)) {
            skipRecord(record, MISSING_FIELD, null);
            return;
        }
        TransferEvent transferEvent;
        try {
            transferEvent = transferEventFromSpecificRecord(event, UUID.fromString(id.get()));
        } catch (IllegalArgumentException e) {
            // The id and the amount are refused alike: one catch covers both.
            skipRecord(record, "record has a value the stream cannot read", e);
            return;
        }
        relayTransferEvent.relayTransferEvent(transferEvent);
    }

    // The fields the schema leaves optional that the event of an outcome cannot do without.
    private static boolean isMissingOutcomeField(SpecificRecord event) {
        return event instanceof TransferBlocked blocked && blocked.getConfirmationDeadline() == null
                || event instanceof TransferFailed failed && failed.getReason() == null;
    }

    private static TransferEvent transferEventFromSpecificRecord(SpecificRecord event, UUID eventId) {
        return switch (event) {
            case TransferPosted posted ->
                new TransferEvent(
                        eventId,
                        TransferEvent.Outcome.POSTED,
                        posted.getTransferId(),
                        posted.getSenderId(),
                        posted.getRecipientId(),
                        amountFromWrittenAmount(posted.getAmount(), posted.getCurrency()),
                        posted.getCurrency(),
                        null,
                        null);
            case TransferBlocked blocked ->
                new TransferEvent(
                        eventId,
                        TransferEvent.Outcome.BLOCKED,
                        blocked.getTransferId(),
                        blocked.getSenderId(),
                        blocked.getRecipientId(),
                        amountFromWrittenAmount(blocked.getAmount(), blocked.getCurrency()),
                        blocked.getCurrency(),
                        null,
                        blocked.getConfirmationDeadline());
            case TransferFailed failed ->
                new TransferEvent(
                        eventId,
                        TransferEvent.Outcome.FAILED,
                        failed.getTransferId(),
                        failed.getSenderId(),
                        failed.getRecipientId(),
                        amountFromWrittenAmount(failed.getAmount(), failed.getCurrency()),
                        failed.getCurrency(),
                        convertFailureReason(failed.getReason()),
                        null);
            default -> throw new IllegalStateException("the decoder reads no " + event.getSchema());
        };
    }

    // A reason this service does not know yet is left out: the parties still learn that the
    // transfer failed.
    private static TransferFailureReason convertFailureReason(FailureReason reason) {
        return reason == FailureReason.UNKNOWN ? null : TransferFailureReason.valueOf(reason.name());
    }

    private static BigDecimal amountFromWrittenAmount(String amount, String currency) {
        return Money.newInstance(amount, currency).amount();
    }

    /** A null cause is ignored by the logger. */
    private static void skipRecord(ConsumerRecord<String, byte[]> record, String reason, Exception cause) {
        log.warn(
                "activity stream skipped a record",
                kv(LogFields.KAFKA_TOPIC, record.topic()),
                kv(LogFields.KAFKA_PARTITION, record.partition()),
                kv(LogFields.KAFKA_OFFSET, record.offset()),
                kv(LogFields.REASON, reason),
                cause);
    }
}
