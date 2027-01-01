package dev.treyer.sagapay.ledger.adapter.in.seed;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;
import dev.treyer.sagapay.common.domain.Money;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Reads and checks the whole manifest, so that a faulty one creates no account at all. The manifest's
 * schema is the contract the scripts that generate and read manifests check too.
 */
final class SeedManifestReader {

    private static final String SCHEMA_RESOURCE = "/seed/manifest.schema.json";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final String SCHEMA_TEXT = readSchemaText();
    private static final JsonNode SCHEMA_DOCUMENT = MAPPER.readTree(SCHEMA_TEXT);
    private static final Schema SCHEMA = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(new ByteArrayInputStream(SCHEMA_TEXT.getBytes(StandardCharsets.UTF_8)), InputFormat.JSON);

    private SeedManifestReader() {}

    static List<SeedIdentity> read(Path path) {
        String text;
        try {
            text = Files.readString(path);
        } catch (IOException e) {
            throw new SeedManifestException("seed manifest " + path + " cannot be read", e);
        }
        JsonNode document;
        try {
            document = MAPPER.readTree(text);
        } catch (JacksonException e) {
            throw new SeedManifestException("seed manifest " + path + " is not valid JSON", e);
        }
        List<Error> errors = SCHEMA.validate(text, InputFormat.JSON);
        if (!errors.isEmpty()) {
            throw refusal(path, errors.getFirst());
        }
        List<SeedIdentity> identities =
                MAPPER.treeToValue(document, SeedManifest.class).identities();
        Set<String> ids = new HashSet<>();
        Set<String> handles = new HashSet<>();
        for (int position = 0; position < identities.size(); position++) {
            SeedIdentity identity = identities.get(position);
            if (!ids.add(identity.id())) {
                throw refusal(path, position, "id " + identity.id() + " is used twice");
            }
            if (!handles.add(identity.handle())) {
                throw refusal(path, position, "handle " + identity.handle() + " is used twice");
            }
            requireValidOpeningBalance(path, position, identity);
        }
        return List.copyOf(identities);
    }

    // The schema cannot express what each currency allows, and an account opened with such a balance
    // could not be read back.
    private static void requireValidOpeningBalance(Path path, int position, SeedIdentity identity) {
        try {
            Money.newInstance(identity.openingBalance(), identity.currency());
        } catch (IllegalArgumentException e) {
            throw new SeedManifestException(
                    refusalMessage(
                            path,
                            position,
                            "openingBalance " + identity.openingBalance() + " is not a valid amount of "
                                    + identity.currency() + ": " + e.getMessage()),
                    e);
        }
    }

    // The reason of a refusal is the description the schema gives the property at fault. The error's
    // location is the manifest, identities, one identity, or one field of an identity.
    private static SeedManifestException refusal(Path path, Error error) {
        NodePath location = error.getInstanceLocation();
        boolean unknownProperty = "additionalProperties".equals(error.getKeyword());
        if (location.getNameCount() < 2) {
            String reason = unknownProperty
                    ? error.getProperty() + " is not a field of the manifest"
                    : description(SCHEMA_DOCUMENT.path("properties").path("identities"));
            return new SeedManifestException("seed manifest " + path + ": " + reason);
        }
        int position = Integer.parseInt(String.valueOf(location.getElement(1)));
        JsonNode identity = SCHEMA_DOCUMENT.path("$defs").path("identity");
        if (location.getNameCount() > 2) {
            String field = String.valueOf(location.getElement(2));
            return refusal(
                    path, position, description(identity.path("properties").path(field)));
        }
        if (unknownProperty) {
            return refusal(path, position, error.getProperty() + " is not a field of an identity");
        }
        if ("required".equals(error.getKeyword())) {
            return refusal(
                    path, position, description(identity.path("properties").path(error.getProperty())));
        }
        return refusal(path, position, description(identity));
    }

    private static String description(JsonNode schema) {
        return schema.path("description").asString();
    }

    private static SeedManifestException refusal(Path path, int position, String reason) {
        return new SeedManifestException(refusalMessage(path, position, reason));
    }

    private static String refusalMessage(Path path, int position, String reason) {
        return "seed manifest " + path + ", identity " + position + ": " + reason;
    }

    private static String readSchemaText() {
        try (InputStream schema = SeedManifestReader.class.getResourceAsStream(SCHEMA_RESOURCE)) {
            if (schema == null) {
                throw new IllegalStateException("the seed manifest schema " + SCHEMA_RESOURCE + " is not packaged");
            }
            return new String(schema.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
