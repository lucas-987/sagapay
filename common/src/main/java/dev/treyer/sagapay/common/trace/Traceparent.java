package dev.treyer.sagapay.common.trace;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The W3C {@code traceparent} value that links a span to its trace: the trace id, the id of the
 * calling span and the trace flags, whose lowest bit says the trace is sampled.
 */
public record Traceparent(String traceId, String spanId, int flags) {

    /** The name of the Kafka header, and of the key under which an outbox row stores the value. */
    public static final String HEADER_NAME = "traceparent";

    private static final Pattern FORMAT =
            Pattern.compile("00-(?<trace>[0-9a-f]{32})-(?<span>[0-9a-f]{16})-(?<flags>[0-9a-f]{2})");
    private static final String NO_TRACE_ID = "0".repeat(32);
    private static final String NO_SPAN_ID = "0".repeat(16);
    private static final int SAMPLED = 1;

    public static Traceparent newInstance(String traceId, String spanId, boolean sampled) {
        return new Traceparent(traceId, spanId, sampled ? SAMPLED : 0);
    }

    /** Empty when the ids are not those of a span, as a tracer that records nothing hands out. */
    public static Optional<Traceparent> findFor(String traceId, String spanId, boolean sampled) {
        return findInHeader(newInstance(traceId, spanId, sampled).header());
    }

    /** Empty for an absent or malformed value: a caller then goes on without a parent trace. */
    public static Optional<Traceparent> findInHeader(String header) {
        if (header == null) {
            return Optional.empty();
        }
        Matcher matcher = FORMAT.matcher(header);
        if (!matcher.matches()
                || NO_TRACE_ID.equals(matcher.group("trace"))
                || NO_SPAN_ID.equals(matcher.group("span"))) {
            return Optional.empty();
        }
        return Optional.of(new Traceparent(
                matcher.group("trace"), matcher.group("span"), Integer.parseInt(matcher.group("flags"), 16)));
    }

    public boolean isSampled() {
        return (flags & SAMPLED) != 0;
    }

    public String header() {
        return "00-%s-%s-%02x".formatted(traceId, spanId, flags);
    }
}
