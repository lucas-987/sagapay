package dev.treyer.sagapay.common.event;

import com.microsoft.kiota.ApiException;
import io.apicurio.registry.client.RegistryClientFactory;
import io.apicurio.registry.client.common.HttpAdapterType;
import io.apicurio.registry.client.common.RegistryClientOptions;
import io.apicurio.registry.resolver.client.RegistryClientFacade;
import io.apicurio.registry.resolver.client.RegistryClientFacadeImpl;
import io.apicurio.registry.resolver.client.RegistryVersionCoordinates;
import io.apicurio.registry.resolver.config.SchemaResolverConfig;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.serde.avro.AvroSerdeConfig;
import io.apicurio.registry.serde.avro.strategy.QualifiedRecordIdStrategy;
import io.apicurio.registry.types.ArtifactType;
import org.apache.avro.Schema;
import org.apache.avro.SchemaParseException;
import org.apache.avro.specific.SpecificData;
import org.apache.avro.specific.SpecificRecord;

import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The registry, as the serializers of its library read it. Nothing is ever registered from here: the
 * deployment registers the published schemas before the services start.
 */
public class AvroSchemaRegistryClient {

    private static final int NOT_FOUND = 404;
    // A schema never changes under its identifier, so what was loaded at startup never expires: a
    // running service then needs no registry.
    private static final Duration SCHEMA_CACHE_LIFETIME = Duration.ofDays(36_500);

    private final RegistryClientFacade registry;

    public AvroSchemaRegistryClient(URI url, Duration timeout) {
        // The serializers' own settings offer no request timeout, and their client then waits forever:
        // it is built here. Retrying is left to whoever asked, which keeps the timeout the bound.
        RegistryClientOptions options = RegistryClientOptions.create(url.toString())
                .httpAdapter(HttpAdapterType.JDK)
                .requestTimeout(timeout.toMillis(), timeout.toMillis())
                .disableRetry();
        this.registry = new RegistryClientFacadeImpl(RegistryClientFactory.create(options));
    }

    RegistryClientFacade facade() {
        return registry;
    }

    Map<String, Object> getSerdeSettings(List<Class<? extends SpecificRecord>> records) {
        Map<String, Object> settings = new HashMap<>();
        // The subject of a schema is the full name of its record, as the deployment registers it.
        settings.put(SchemaResolverConfig.ARTIFACT_RESOLVER_STRATEGY, QualifiedRecordIdStrategy.class.getName());
        settings.put(SchemaResolverConfig.AUTO_REGISTER_ARTIFACT, false);
        // The registry holds the text of the schema files, which differs in layout from a parsed schema.
        settings.put(SchemaResolverConfig.CANONICALIZE, true);
        settings.put(SchemaResolverConfig.CHECK_PERIOD_MS, SCHEMA_CACHE_LIFETIME.toMillis());
        // A schema with a named type of its own is otherwise cached under one text and looked up under
        // another, so that every record asks the registry.
        settings.put(SchemaResolverConfig.DEREFERENCE_SCHEMA, true);
        settings.put(AvroSerdeConfig.USE_SPECIFIC_AVRO_READER, true);
        settings.put(AvroSerdeConfig.AVRO_DATUM_PROVIDER, AvroSchemaFileDatumProvider.class.getName());
        settings.put(AvroSchemaFileDatumProvider.RECORDS_SETTING, records);
        return settings;
    }

    /**
     * The identifier under which the schema of the record is registered in the subject named after it.
     *
     * @throws IllegalStateException when the subject does not hold that schema
     * @throws SchemaRegistryUnavailableException when the registry does not answer
     */
    long lookupSchemaId(Class<? extends SpecificRecord> record) {
        String subject = SpecificData.get().getSchema(record).getFullName();
        String schema = AvroSchemaFileDatumProvider.readSchemaFile(record).toString();
        List<RegistryVersionCoordinates> versions;
        try {
            versions = registry.searchVersionsByContent(
                    schema,
                    ArtifactType.AVRO,
                    ArtifactReference.builder().artifactId(subject).build(),
                    true);
        } catch (RuntimeException e) {
            throw getUnavailableFailure(e);
        }
        if (versions.isEmpty()) {
            throw new IllegalStateException("the schema of subject " + subject + " is not registered");
        }
        return versions.getFirst().getContentId();
    }

    /**
     * The schema an identifier stands for, empty when the registry has none under it.
     *
     * @throws SchemaRegistryUnavailableException when the registry does not answer
     */
    Optional<Schema> findSchema(int id) {
        try {
            return Optional.of(new Schema.Parser().parse(registry.getSchemaByContentId((long) id)));
        } catch (RuntimeException e) {
            if (isNotFound(e)) {
                return Optional.empty();
            }
            throw getReadFailure(id, e);
        }
    }

    RuntimeException getReadFailure(int id, RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SchemaParseException) {
                return new UnreadableEventException("schema " + id + " of the registry is not an Avro schema", failure);
            }
        }
        if (isNotFound(failure)) {
            return new UnreadableEventException("no schema has the identifier " + id, failure);
        }
        return getUnavailableFailure(failure);
    }

    static SchemaRegistryUnavailableException getUnavailableFailure(RuntimeException cause) {
        return new SchemaRegistryUnavailableException("the schema registry does not answer", cause);
    }

    private static boolean isNotFound(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ApiException answer && answer.getResponseStatusCode() == NOT_FOUND) {
                return true;
            }
        }
        return false;
    }
}
