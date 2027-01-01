package dev.treyer.sagapay.common.event;

import io.apicurio.registry.serde.avro.AvroSerdeConfig;
import io.apicurio.registry.serde.avro.DefaultAvroDatumProvider;
import org.apache.avro.Schema;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DatumReader;
import org.apache.avro.io.Decoder;
import org.apache.avro.specific.SpecificData;
import org.apache.avro.specific.SpecificRecord;
import org.apache.avro.util.ClassSecurityValidator;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * What the serializers know of the events: the schema of a record as the deployment registers it, the
 * file the class was generated from, and the records a reader accepts. The class's own schema holds
 * Java settings the registered one lacks, so the registry finds no schema with that content.
 */
public class AvroSchemaFileDatumProvider extends DefaultAvroDatumProvider<SpecificRecord> {

    /** The records read, among the settings of a deserializer. */
    static final String RECORDS_SETTING = "sagapay.event.records";

    private static final String SCHEMA_DIRECTORY = "/avro/";
    private static final String SCHEMA_SUFFIX = ".avsc";
    private static final Set<Class<?>> TRUSTED = ConcurrentHashMap.newKeySet();

    // Avro builds no class it was not told to trust, and the setting is global to the JVM.
    static {
        ClassSecurityValidator.setGlobal(
                ClassSecurityValidator.composite(ClassSecurityValidator.getGlobal(), TRUSTED::contains));
    }

    private final Map<Class<?>, Schema> schemas = new ConcurrentHashMap<>();
    private Set<String> readableNames = Set.of();

    @Override
    public void configure(AvroSerdeConfig config) {
        super.configure(config);
        @SuppressWarnings("unchecked")
        List<Class<? extends SpecificRecord>> records =
                (List<Class<? extends SpecificRecord>>) config.originals().get(RECORDS_SETTING);
        TRUSTED.addAll(records);
        records.forEach(AvroSchemaFileDatumProvider::trustEnumsOf);
        readableNames = records.stream()
                .map(record -> SpecificData.get().getSchema(record).getFullName())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public Schema toSchema(SpecificRecord record) {
        return schemas.computeIfAbsent(record.getClass(), AvroSchemaFileDatumProvider::readSchemaFile);
    }

    // The library reads a record of any class it finds and ignores what follows it.
    @Override
    public DatumReader<SpecificRecord> createDatumReader(Schema writer) {
        if (!readableNames.contains(writer.getFullName())) {
            throw new UnreadableEventException("the value is a " + writer.getFullName() + ", which is not read here");
        }
        DatumReader<SpecificRecord> reader = super.createDatumReader(writer);
        return new DatumReader<>() {
            @Override
            public void setSchema(Schema schema) {
                reader.setSchema(schema);
            }

            @Override
            public SpecificRecord read(SpecificRecord reuse, Decoder decoder) throws IOException {
                SpecificRecord event = reader.read(reuse, decoder);
                AvroEventWireFormat.requireEndOfValue((BinaryDecoder) decoder);
                return event;
            }
        };
    }

    // An enum of a record is a class of its own, which Avro builds too.
    private static void trustEnumsOf(Class<? extends SpecificRecord> record) {
        SpecificData.get()
                .getSchema(record)
                .getFields()
                .forEach(field -> trustEnumsOf(record.getClassLoader(), field.schema()));
    }

    private static void trustEnumsOf(ClassLoader loader, Schema schema) {
        switch (schema.getType()) {
            case ENUM -> TRUSTED.add(loadClass(loader, schema.getFullName()));
            case ARRAY -> trustEnumsOf(loader, schema.getElementType());
            case UNION -> schema.getTypes().forEach(branch -> trustEnumsOf(loader, branch));
            default -> {}
        }
    }

    private static Class<?> loadClass(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("no class was generated for " + name, e);
        }
    }

    static Schema readSchemaFile(Class<?> record) {
        String file = SCHEMA_DIRECTORY + record.getSimpleName() + SCHEMA_SUFFIX;
        try (InputStream schema = record.getResourceAsStream(file)) {
            if (schema == null) {
                throw new IllegalStateException("no schema file " + file + " on the classpath");
            }
            return new Schema.Parser().parse(schema);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
