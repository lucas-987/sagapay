package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;

import java.time.Duration;
import java.util.List;

/** Writes and reads the payload of an event, against the schemas of the tests' registry. */
public final class EventPayloads {

    private static final List<Class<? extends SpecificRecord>> RECORDS = List.of(
            TransferInitiated.class,
            FundsReserved.class,
            TransferPosted.class,
            TransferBlocked.class,
            TransferFailed.class,
            TransferCleared.class,
            TransferFlagged.class);
    private static final AvroSchemaRegistryClient REGISTRY =
            new AvroSchemaRegistryClient(SchemaRegistryContainer.url(), Duration.ofSeconds(5));
    private static final AvroEventDecoder DECODER = new AvroEventDecoder(REGISTRY, RECORDS);
    private static final AvroEventEncoder ENCODER = new AvroEventEncoder(REGISTRY, RECORDS);

    private EventPayloads() {}

    public static byte[] encode(SpecificRecord event) {
        return ENCODER.encode(event);
    }

    public static AvroEventDecoder decoder() {
        return DECODER;
    }

    public static SpecificRecord decode(Object payload) {
        return DECODER.decode((byte[]) payload);
    }
}
