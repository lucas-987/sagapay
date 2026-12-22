package dev.treyer.sagapay.common.trace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TraceparentTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    @Test
    void aSampledTraceparentIsWrittenWithTheSampledFlag() {
        assertThat(Traceparent.newInstance(TRACE_ID, SPAN_ID, true).header())
                .isEqualTo("00-" + TRACE_ID + "-" + SPAN_ID + "-01");
    }

    @Test
    void anUnsampledTraceparentIsWrittenWithoutTheSampledFlag() {
        assertThat(Traceparent.newInstance(TRACE_ID, SPAN_ID, false).header())
                .isEqualTo("00-" + TRACE_ID + "-" + SPAN_ID + "-00");
    }

    @Test
    void aWrittenTraceparentIsReadBack() {
        Optional<Traceparent> read = Traceparent.findInHeader("00-" + TRACE_ID + "-" + SPAN_ID + "-01");

        assertThat(read).contains(Traceparent.newInstance(TRACE_ID, SPAN_ID, true));
        assertThat(read.orElseThrow().isSampled()).isTrue();
    }

    @Test
    void aTraceparentWithoutTheSampledFlagIsNotSampled() {
        assertThat(Traceparent.findInHeader("00-" + TRACE_ID + "-" + SPAN_ID + "-00")
                        .orElseThrow()
                        .isSampled())
                .isFalse();
    }

    @ParameterizedTest(name = "[{0}]")
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "garbage",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01-extra",
                "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                "00-4bf92f3577b34da6a3ce929d0e0e47-00f067aa0ba902b7-01",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba9-01",
                "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01",
                "00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01",
                "00-4bf92f3577b34da6a3ce929d0e0e473z-00f067aa0ba902b7-01",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-zz",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-1"
            })
    void aMalformedTraceparentIsNotRead(String header) {
        assertThat(Traceparent.findInHeader(header)).isEmpty();
    }

    @Test
    void theIdsOfASpanMakeATraceparent() {
        assertThat(Traceparent.findFor(TRACE_ID, SPAN_ID, true))
                .contains(Traceparent.newInstance(TRACE_ID, SPAN_ID, true));
    }

    @ParameterizedTest(name = "trace id [{0}], span id [{1}]")
    @CsvSource(value = {"'', 00f067aa0ba902b7", "4bf92f3577b34da6a3ce929d0e0e4736, ''", "short, 00f067aa0ba902b7"})
    void idsThatAreNotThoseOfASpanMakeNoTraceparent(String traceId, String spanId) {
        assertThat(Traceparent.findFor(traceId, spanId, true)).isEmpty();
    }
}
