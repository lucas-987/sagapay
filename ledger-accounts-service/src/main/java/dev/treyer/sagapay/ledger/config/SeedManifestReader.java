package dev.treyer.sagapay.ledger.config;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Reads and checks the whole manifest, so that a faulty one creates no account at all. */
public final class SeedManifestReader {

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern CURRENCY_PATTERN = Pattern.compile("[A-Z]{3}");
    private static final Pattern BALANCE_PATTERN = Pattern.compile("\\d+(\\.\\d{1,4})?");

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private SeedManifestReader() {}

    public static List<SeedIdentity> read(Path path) {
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
        JsonNode identities = document.get("identities");
        if (identities == null || !identities.isArray()) {
            throw new SeedManifestException("seed manifest " + path + " must hold an \"identities\" list");
        }
        if (identities.isEmpty()) {
            throw new SeedManifestException("seed manifest " + path + " must hold at least one identity");
        }
        List<SeedIdentity> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> handles = new HashSet<>();
        for (JsonNode raw : identities) {
            int position = result.size();
            SeedIdentity identity = readIdentity(path, position, raw);
            if (!ids.add(identity.id())) {
                throw refusal(path, position, "id " + identity.id() + " is used twice");
            }
            if (!handles.add(identity.handle())) {
                throw refusal(path, position, "handle " + identity.handle() + " is used twice");
            }
            result.add(identity);
        }
        return List.copyOf(result);
    }

    private static SeedIdentity readIdentity(Path path, int position, JsonNode raw) {
        return new SeedIdentity(
                text(
                        path,
                        position,
                        raw,
                        "id",
                        value -> UUID_PATTERN.matcher(value).matches(),
                        "id must be a UUID"),
                text(path, position, raw, "handle", value -> !value.isEmpty(), "handle must be a non-empty string"),
                text(
                        path,
                        position,
                        raw,
                        "displayName",
                        value -> !value.isEmpty(),
                        "displayName must be a non-empty string"),
                text(
                        path,
                        position,
                        raw,
                        "currency",
                        value -> CURRENCY_PATTERN.matcher(value).matches(),
                        "currency must be three capital letters"),
                text(
                        path,
                        position,
                        raw,
                        "openingBalance",
                        value -> BALANCE_PATTERN.matcher(value).matches(),
                        "openingBalance must be a decimal string with at most four decimals, zero or more"),
                requireBooleanField(path, position, raw, "login", "login must be true or false")
                        .asBoolean());
    }

    private static String text(
            Path path, int position, JsonNode raw, String field, Predicate<String> isValid, String reason) {
        JsonNode value = raw.get(field);
        if (value == null || !value.isString() || !isValid.test(value.asString())) {
            throw refusal(path, position, reason);
        }
        return value.asString();
    }

    private static JsonNode requireBooleanField(Path path, int position, JsonNode raw, String field, String reason) {
        JsonNode value = raw.get(field);
        if (value == null || !value.isBoolean()) {
            throw refusal(path, position, reason);
        }
        return value;
    }

    private static SeedManifestException refusal(Path path, int position, String reason) {
        return new SeedManifestException("seed manifest " + path + ", identity " + position + ": " + reason);
    }
}
