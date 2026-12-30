package dev.treyer.sagapay.fraud.adapter.out.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FraudResultEventsTest {

    @Test
    @DisplayName("A row is sent with its bytes unchanged, keyed by the transfer, under its CloudEvents headers")
    void aRowIsSentAsItIsStored() {
        UUID id = UUID.fromString("0b1a7c52-7d5e-4a39-9f0e-2f6c1d8e4a10");
        UUID transfer = UUID.fromString("6f0c6a1e-3b7a-4a88-8c11-5d9a1e0b7c22");
        byte[] payload = {0, 0, 0, 0, 7, 42};

        ProducerRecord<String, byte[]> record = FraudResultEvents.producerRecordFromPublishableEvent(
                new PublishableEvent(
                        id, transfer, "TransferFlagged.v1", payload, null, Instant.parse("2026-03-01T10:15:30.123Z")),
                "payments.fraud.results");

        assertThat(record.topic()).isEqualTo("payments.fraud.results");
        assertThat(record.key()).isEqualTo(transfer.toString());
        assertThat(record.value()).isEqualTo(payload);
        Map<String, String> headers = new LinkedHashMap<>();
        for (Header header : record.headers()) {
            headers.put(header.key(), new String(header.value(), StandardCharsets.UTF_8));
        }
        assertThat(headers)
                .containsExactly(
                        Map.entry("ce_specversion", "1.0"),
                        Map.entry("ce_id", id.toString()),
                        Map.entry("ce_source", "fraud-detection-service"),
                        Map.entry("ce_type", "TransferFlagged.v1"),
                        Map.entry("ce_subject", transfer.toString()),
                        Map.entry("ce_time", "2026-03-01T10:15:30.123Z"));
    }
}
