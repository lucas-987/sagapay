package dev.treyer.sagapay.fraud.adapter.out.outbox;

import dev.treyer.sagapay.common.event.CloudEventHeaders;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;

/** The record of {@code payments.fraud.results}, kept apart so that it is checked without a broker. */
final class FraudResultEvents {

    static final String SOURCE = "fraud-detection-service";

    private FraudResultEvents() {}

    static ProducerRecord<String, byte[]> producerRecordFromPublishableEvent(PublishableEvent event, String topic) {
        ProducerRecord<String, byte[]> record =
                new ProducerRecord<>(topic, event.aggregateId().toString(), event.payload());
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
