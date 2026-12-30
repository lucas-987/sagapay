package dev.treyer.sagapay.common.event;

import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.serde.avro.AvroKafkaDeserializer;
import org.apache.avro.specific.SpecificRecord;

import java.util.List;

/**
 * Decodes the events a service reads, into the classes it was built for, with the registry's
 * deserializer. The current schemas of those records are loaded when the decoder is built, so that the
 * service keeps reading them without the registry and does not start without it; the schema of another
 * version of a record is read from the registry the first time a record needs it.
 */
public class AvroEventDecoder {

    private final AvroSchemaRegistryClient registry;
    private final AvroKafkaDeserializer<SpecificRecord> deserializer;

    public AvroEventDecoder(AvroSchemaRegistryClient registry, List<Class<? extends SpecificRecord>> records) {
        this.registry = registry;
        this.deserializer = new AvroKafkaDeserializer<>(registry.facade());
        deserializer.configure(registry.getSerdeSettings(records), false);
        for (Class<? extends SpecificRecord> record : records) {
            loadSchema(Math.toIntExact(registry.lookupSchemaId(record)));
        }
    }

    /**
     * The event the bytes hold.
     *
     * @throws UnreadableEventException when the bytes are not an event of one of the records
     * @throws SchemaRegistryUnavailableException when their schema is unknown here and the registry
     *         does not answer
     */
    public SpecificRecord decode(byte[] bytes) {
        int schemaId = AvroEventWireFormat.findSchemaId(bytes)
                .orElseThrow(() -> new UnreadableEventException(AvroEventWireFormat.UNKNOWN_FORMAT));
        // Loaded on its own, so that a failure of the registry is told from bytes that cannot be read.
        loadSchema(schemaId);
        try {
            return deserializer.deserialize(AvroEventEncoder.NO_TOPIC, bytes);
        } catch (UnreadableEventException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new UnreadableEventException("the value does not match schema " + schemaId, e);
        }
    }

    /** Into the cache the deserializer reads: the registry is asked once for each identifier. */
    private void loadSchema(int schemaId) {
        try {
            deserializer
                    .getSchemaResolver()
                    .resolveSchemaByArtifactReference(ArtifactReference.builder()
                            .contentId((long) schemaId)
                            .build());
        } catch (RuntimeException e) {
            throw registry.getReadFailure(schemaId, e);
        }
    }
}
