package dev.treyer.sagapay.orchestrator.adapter.out.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

class TransferEventsTest {

    @Test
    void aRowIsSentAsItsStoredBytesUnderTheAttributesOfItsColumns() {
        UUID rowId = UUID.fromString("0b1a7c52-7d5e-4a39-9f0e-2f6c1d8e4a10");
        UUID transfer = UUID.fromString("6f0c6a1e-3b7a-4a88-8c11-5d9a1e0b7c22");
        byte[] payload = {0, 0, 0, 0, 7, 42};

        ProducerRecord<String, byte[]> record = TransferEvents.producerRecordFromPublishableEvent(
                new PublishableEvent(
                        rowId,
                        transfer,
                        "a-sender",
                        "FundsReserved.v1",
                        payload,
                        null,
                        Instant.parse("2026-12-01T10:00:00.123456Z")),
                "payments.transfers");

        assertThat(record.topic()).isEqualTo("payments.transfers");
        assertThat(record.key()).isEqualTo("a-sender");
        assertThat(record.value()).isSameAs(payload);
        assertThat(headersOf(record.headers()))
                .containsExactly(
                        "ce_specversion=1.0",
                        "ce_id=0b1a7c52-7d5e-4a39-9f0e-2f6c1d8e4a10",
                        "ce_source=transfer-orchestrator",
                        "ce_type=FundsReserved.v1",
                        "ce_subject=6f0c6a1e-3b7a-4a88-8c11-5d9a1e0b7c22",
                        "ce_time=2026-12-01T10:00:00.123456Z");
    }

    private static List<String> headersOf(Iterable<Header> headers) {
        return StreamSupport.stream(headers.spliterator(), false)
                .map(header -> header.key() + "=" + new String(header.value(), StandardCharsets.UTF_8))
                .toList();
    }
}
