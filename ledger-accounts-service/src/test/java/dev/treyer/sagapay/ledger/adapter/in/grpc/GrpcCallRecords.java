package dev.treyer.sagapay.ledger.adapter.in.grpc;

import io.opentelemetry.api.trace.SpanKind;
import org.springframework.boot.test.system.CapturedOutput;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** What a gRPC call of a test left behind: its log line and the trace of its server span. */
final class GrpcCallRecords {

    /** What the encoder writes on every line, whatever the event. */
    private static final List<String> ENCODER_FIELDS = List.of(
            "@timestamp",
            "@version",
            "logger_name",
            "thread_name",
            "level_value",
            "spanId",
            "service",
            "version",
            "tenant",
            "SERVICE_NAME",
            "SERVICE_VERSION");

    private GrpcCallRecords() {}

    /** The one line holding {@code message}, without the encoder's own fields. */
    static Map<String, Object> theFieldsOfTheOnlyLine(CapturedOutput output, String message) {
        List<String> lines = Arrays.stream(output.getOut().split("\n"))
                .filter(line -> line.contains(message))
                .toList();
        assertThat(lines).hasSize(1);
        Map<String, Object> fields = new LinkedHashMap<>();
        JsonMapper.builder()
                .build()
                .readValue(lines.get(0), Map.class)
                .forEach((name, value) -> fields.put((String) name, value));
        fields.keySet().removeAll(ENCODER_FIELDS);
        return fields;
    }

    /** The server span may end just after the client has its answer. */
    static String theServerTraceId(LedgerGrpcServerSpanTest.RecordingSpanProcessor spans, String spanName) {
        return await().until(
                        () -> spans.endedSpans().stream()
                                .filter(span -> span.getKind() == SpanKind.SERVER)
                                .filter(span -> span.getName().equals(spanName))
                                .findFirst(),
                        Optional::isPresent)
                .orElseThrow()
                .getTraceId();
    }
}
