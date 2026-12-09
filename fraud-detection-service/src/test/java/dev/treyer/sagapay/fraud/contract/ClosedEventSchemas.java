package dev.treyer.sagapay.fraud.contract;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The {@code data} schema of each message of {@code events.asyncapi.yaml}, closed: the contract
 * leaves its objects open, so that a consumer tolerates a field it does not know, but a producer must
 * write only what the contract declares. Every object, inside a list too, gets
 * {@code additionalProperties: false}, once its {@code allOf} parts are merged: closing each part
 * alone would refuse the fields of the others.
 */
final class ClosedEventSchemas {

    private static final String DOCUMENT = "asyncapi/events.asyncapi.yaml";
    private static final String SCHEMA_REF_PREFIX = "#/components/schemas/";
    // AsyncAPI 3's default schema format is a superset of JSON Schema draft 7.
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Map<String, Object> document;

    /** {@code document}: an AsyncAPI document read as YAML maps and lists. */
    ClosedEventSchemas(Map<String, Object> document) {
        this.document = document;
    }

    static ClosedEventSchemas load() {
        try (InputStream in = ClosedEventSchemas.class.getClassLoader().getResourceAsStream(DOCUMENT)) {
            return new ClosedEventSchemas(
                    new Yaml().load(Objects.requireNonNull(in, DOCUMENT + " is not on the classpath")));
        } catch (IOException e) {
            throw new IllegalStateException(DOCUMENT + " cannot be read", e);
        }
    }

    /** The errors of a {@code data} payload, written as JSON, against the closed schema of its message. */
    List<Error> validateData(String messageName, String dataJson) {
        return closedDataSchemaOf(messageName).validate(dataJson, InputFormat.JSON);
    }

    private Schema closedDataSchemaOf(String messageName) {
        Map<String, Object> message = map(map(map(document, "components"), "messages"), messageName);
        if (message.isEmpty()) {
            throw new IllegalArgumentException("no message " + messageName);
        }
        Object data = null;
        for (Object part : list(map(message, "payload").get("allOf"))) {
            Object properties = castMap(part).get("properties");
            if (properties != null && castMap(properties).get("data") != null) {
                data = castMap(properties).get("data");
            }
        }
        if (data == null) {
            throw new IllegalArgumentException("message " + messageName + " declares no data");
        }
        return REGISTRY.getSchema(JSON.writeValueAsString(close(data)), InputFormat.JSON);
    }

    private Object close(Object node) {
        if (!(node instanceof Map<?, ?>)) {
            return node;
        }
        Map<String, Object> schema = castMap(node);
        if (schema.get("$ref") instanceof String ref) {
            return close(resolve(ref));
        }
        if (schema.get("allOf") instanceof List<?> parts) {
            return closeObject(merge(parts));
        }
        if ("object".equals(schema.get("type")) || schema.containsKey("properties")) {
            return closeObject(schema);
        }
        if (schema.containsKey("items")) {
            Map<String, Object> closed = new LinkedHashMap<>(schema);
            closed.put("items", close(schema.get("items")));
            return closed;
        }
        return schema;
    }

    private Map<String, Object> merge(List<?> parts) {
        Map<String, Object> properties = new LinkedHashMap<>();
        Set<Object> required = new LinkedHashSet<>();
        for (Object part : parts) {
            Map<String, Object> closed = castMap(close(part));
            properties.putAll(map(closed, "properties"));
            required.addAll(list(closed.get("required")));
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.put("type", "object");
        merged.put("required", new ArrayList<>(required));
        merged.put("properties", properties);
        return merged;
    }

    private Map<String, Object> closeObject(Map<String, Object> schema) {
        Map<String, Object> properties = new LinkedHashMap<>();
        map(schema, "properties").forEach((name, property) -> properties.put(name, close(property)));
        Map<String, Object> closed = new LinkedHashMap<>(schema);
        closed.put("properties", properties);
        closed.put("additionalProperties", false);
        return closed;
    }

    /** An empty schema accepts anything: a reference that resolves to nothing must stop the test instead. */
    private Map<String, Object> resolve(String ref) {
        Map<String, Object> target =
                map(map(map(document, "components"), "schemas"), ref.replace(SCHEMA_REF_PREFIX, ""));
        if (target.isEmpty()) {
            throw new IllegalArgumentException("unresolved reference " + ref);
        }
        return target;
    }

    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        return value == null ? Map.of() : castMap(value);
    }

    private static List<?> list(Object value) {
        return value == null ? List.of() : (List<?>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }
}
