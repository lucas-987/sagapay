package dev.treyer.sagapay.common.event;

import org.apache.avro.Schema;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * The attributes of an event in CloudEvents binary mode: each one is a Kafka header of its own, and
 * the value of the record holds the data alone.
 */
public final class CloudEventHeaders {

    public static final String SPEC_VERSION = "ce_specversion";
    public static final String ID = "ce_id";
    public static final String SOURCE = "ce_source";
    public static final String TYPE = "ce_type";
    public static final String SUBJECT = "ce_subject";
    public static final String TIME = "ce_time";

    /** The version of CloudEvents the headers follow. */
    public static final String SPEC_VERSION_VALUE = "1.0";

    private CloudEventHeaders() {}

    public static String getEventType(Schema schema) {
        // Taken from the schema that encodes the data, a type cannot state a version the data does not
        // have: the name of the record, then the major version of the contract, which ends its namespace.
        String namespace = schema.getNamespace();
        return schema.getName() + "." + namespace.substring(namespace.lastIndexOf('.') + 1);
    }

    public static Optional<String> findHeaderValue(Headers headers, String name) {
        Header header = headers.lastHeader(name);
        if (header == null || header.value() == null) {
            return Optional.empty();
        }
        return Optional.of(new String(header.value(), StandardCharsets.UTF_8));
    }
}
