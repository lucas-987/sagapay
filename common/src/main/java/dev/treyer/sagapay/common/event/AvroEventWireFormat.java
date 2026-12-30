package dev.treyer.sagapay.common.event;

import org.apache.avro.io.BinaryDecoder;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Optional;

/**
 * Confluent's message format: a marker byte and the identifier of the schema, big-endian, followed
 * by the record in Avro's binary encoding.
 */
final class AvroEventWireFormat {

    private static final byte MARKER = 0;
    static final int PREFIX_LENGTH = 1 + Integer.BYTES;
    static final String UNKNOWN_FORMAT = "the value is not in the message format of the schema registry";

    private AvroEventWireFormat() {}

    /** Empty when the bytes are not in this format. */
    static Optional<Integer> findSchemaId(byte[] bytes) {
        if (bytes == null || bytes.length < PREFIX_LENGTH || bytes[0] != MARKER) {
            return Optional.empty();
        }
        return Optional.of(ByteBuffer.wrap(bytes, 1, Integer.BYTES).getInt());
    }

    /** A value holds its record and nothing after it, which the decoder of Avro does not check by itself. */
    static void requireEndOfValue(BinaryDecoder decoder) throws IOException {
        if (!decoder.isEnd()) {
            throw new UnreadableEventException("bytes are left after the record");
        }
    }
}
