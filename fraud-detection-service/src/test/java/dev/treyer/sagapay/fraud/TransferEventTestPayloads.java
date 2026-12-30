package dev.treyer.sagapay.fraud;

import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Records of {@code payments.transfers} in the form the orchestrator publishes them. */
public final class TransferEventTestPayloads {

    private static final String TOPIC = "payments.transfers";
    private static final AvroEventEncoder ENCODER = new AvroEventEncoder(
            new AvroSchemaRegistryClient(SchemaRegistryContainer.url(), Duration.ofSeconds(5)),
            List.of(
                    TransferInitiated.class,
                    FundsReserved.class,
                    TransferPosted.class,
                    TransferBlocked.class,
                    TransferFailed.class));

    private TransferEventTestPayloads() {}

    /** The service under test publishes strings: the events it consumes need a producer of bytes. */
    public static DefaultKafkaProducerFactory<String, byte[]> producerFactory(KafkaContainer kafka) {
        return new DefaultKafkaProducerFactory<>(
                Map.of("bootstrap.servers", kafka.getBootstrapServers()),
                new StringSerializer(),
                new ByteArraySerializer());
    }

    /** The bytes of an event of the given type name, without its version. */
    public static byte[] encode(String eventName, UUID transfer, UUID sender, UUID recipient, String amount) {
        SpecificRecord event = switch (eventName) {
            case "TransferInitiated" -> new TransferInitiated(transfer, sender, recipient, amount, "EUR");
            case "FundsReserved" -> new FundsReserved(transfer, sender, recipient, amount, "EUR");
            case "TransferPosted" -> new TransferPosted(transfer, sender, recipient, amount, "EUR");
            case "TransferBlocked" ->
                new TransferBlocked(transfer, sender, recipient, amount, "EUR", Instant.parse("2026-03-01T10:17:30Z"));
            case "TransferFailed" ->
                new TransferFailed(
                        transfer,
                        sender,
                        recipient,
                        amount,
                        "EUR",
                        dev.treyer.sagapay.transfer.v1.FailureReason.POST_REJECTED);
            default -> throw new IllegalArgumentException("no event is named " + eventName);
        };
        return ENCODER.encode(event);
    }

    /** A record under the headers the consumers read; a null argument leaves its header out. */
    public static ProducerRecord<String, byte[]> record(String key, String eventId, String type, byte[] value) {
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(TOPIC, key, value);
        if (eventId != null) {
            record.headers().add("ce_id", eventId.getBytes(StandardCharsets.UTF_8));
        }
        if (type != null) {
            record.headers().add("ce_type", type.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }
}
