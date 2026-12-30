package dev.treyer.sagapay.fraud;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import org.apache.avro.specific.SpecificRecord;

import java.time.Duration;
import java.util.List;

/** Reads the value of a record of {@code payments.fraud.results}, as its consumer does. */
public final class FraudResultTestPayloads {

    private static final AvroEventDecoder DECODER = new AvroEventDecoder(
            new AvroSchemaRegistryClient(SchemaRegistryContainer.url(), Duration.ofSeconds(5)),
            List.of(TransferCleared.class, TransferFlagged.class));

    private FraudResultTestPayloads() {}

    public static SpecificRecord decode(byte[] value) {
        return DECODER.decode(value);
    }
}
