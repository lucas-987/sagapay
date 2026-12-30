package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import dev.treyer.sagapay.common.event.CloudEventHeaders;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;

/** The record of {@code payments.transfers}, kept apart so that it is checked without a broker. */
final class TransferEvents {

    static final String SOURCE = "transfer-orchestrator";

    private TransferEvents() {}

    /** The stored bytes as they are, under the attributes the row's columns hold. */
    static ProducerRecord<String, byte[]> producerRecordFromPublishableEvent(PublishableEvent event, String topic) {
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(topic, event.partitionKey(), event.payload());
        addHeader(record, CloudEventHeaders.SPEC_VERSION, CloudEventHeaders.SPEC_VERSION_VALUE);
        addHeader(record, CloudEventHeaders.ID, event.id().toString());
        addHeader(record, CloudEventHeaders.SOURCE, SOURCE);
        addHeader(record, CloudEventHeaders.TYPE, event.eventType());
        addHeader(record, CloudEventHeaders.SUBJECT, event.aggregateId().toString());
        addHeader(record, CloudEventHeaders.TIME, event.createdAt().toString());
        return record;
    }

    private static void addHeader(ProducerRecord<String, byte[]> record, String name, String value) {
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
