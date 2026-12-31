package dev.treyer.sagapay.common.event;

import io.apicurio.registry.serde.avro.AvroKafkaSerializer;
import io.apicurio.registry.serde.data.SerdeMetadata;
import io.apicurio.registry.serde.data.SerdeRecord;
import org.apache.avro.specific.SpecificRecord;

import java.util.List;
import java.util.Set;

/**
 * Encodes the events a service produces, with the registry's serializer. The schemas are looked up
 * when the encoder is built: a service then encodes without the registry, and does not start
 * without it.
 */
public class AvroEventEncoder {

    // The subject of a schema comes from its record, so the topic plays no part in the bytes.
    static final String NO_TOPIC = "";

    private final Set<Class<? extends SpecificRecord>> records;
    private final AvroKafkaSerializer<SpecificRecord> serializer;

    public AvroEventEncoder(AvroSchemaRegistryClient registry, List<Class<? extends SpecificRecord>> records) {
        this.records = Set.copyOf(records);
        this.serializer = new AvroKafkaSerializer<>(registry.facade());
        serializer.configure(registry.getSerdeSettings(records), false);
        for (Class<? extends SpecificRecord> record : records) {
            // The serializer only looks a schema up for a record it writes: its resolver is asked here.
            registry.lookupSchemaId(record);
            try {
                serializer
                        .getSchemaResolver()
                        .resolveSchema(new SerdeRecord<>(new SerdeMetadata(NO_TOPIC, false), emptyRecord(record)));
            } catch (RuntimeException e) {
                throw AvroSchemaRegistryClient.getUnavailableFailure(e);
            }
        }
    }

    /**
     * The bytes of the event in Confluent's message format.
     *
     * @throws RuntimeException when the record does not match its schema
     */
    public byte[] encode(SpecificRecord record) {
        // The serializer would ask the registry for the schema of any other record.
        if (!records.contains(record.getClass())) {
            throw new IllegalArgumentException(
                    "no schema was loaded for " + record.getClass().getName());
        }
        return serializer.serialize(NO_TOPIC, record);
    }

    private static SpecificRecord emptyRecord(Class<? extends SpecificRecord> record) {
        try {
            return record.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(record.getName() + " is not a generated record", e);
        }
    }
}
