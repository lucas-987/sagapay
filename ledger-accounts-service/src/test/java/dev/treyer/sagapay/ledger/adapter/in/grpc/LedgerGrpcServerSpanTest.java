package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.application.service.LedgerService;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.security.TestJwtConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import io.grpc.StatusRuntimeException;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * The server span of a call records how the call ended, so a trace shows a failed call as failed;
 * and the line that logs an unexpected failure carries the trace of that call, so an operator goes
 * from one to the other.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@AutoConfigureTestGrpcTransport
@AutoConfigureTracing
@Import({
    TestcontainersConfiguration.class,
    TestJwtConfiguration.class,
    LedgerGrpcServerSpanTest.Recording.class,
    TestGrpcCertificateConfiguration.class
})
class LedgerGrpcServerSpanTest {

    private static final String GET_BALANCE = "sagapay.ledger.v1.LedgerService/GetBalance";
    private static final AttributeKey<String> GRPC_STATUS_CODE = AttributeKey.stringKey("grpc.status_code");

    /** Keeps every span as it ends, so the test reads it without an exporter. */
    static final class RecordingSpanProcessor implements SpanProcessor {

        private final List<SpanData> ended = new CopyOnWriteArrayList<>();

        List<SpanData> endedSpans() {
            return List.copyOf(ended);
        }

        void forget() {
            ended.clear();
        }

        @Override
        public void onStart(Context parentContext, ReadWriteSpan span) {}

        @Override
        public boolean isStartRequired() {
            return false;
        }

        @Override
        public void onEnd(ReadableSpan span) {
            ended.add(span.toSpanData());
        }

        @Override
        public boolean isEndRequired() {
            return true;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Recording {

        @Bean
        RecordingSpanProcessor recordingSpanProcessor() {
            return new RecordingSpanProcessor();
        }
    }

    /** One bean serves every use case of the ledger, so it is the one to replace. */
    @MockitoBean
    private LedgerService ledgerService;

    @Autowired
    private GrpcChannelFactory channelFactory;

    @Autowired
    private RecordingSpanProcessor spans;

    private LedgerServiceGrpc.LedgerServiceBlockingStub client;

    private final UUID account = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // The context is shared with the other test classes: only this test's call is kept.
        spans.forget();
        client = LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                .withInterceptors(TestTokens.serviceCredentials());
    }

    @Test
    void theServerSpanOfACallThatSucceedsRecordsOk() throws InterruptedException {
        when(ledgerService.getBalance(account)).thenReturn(Money.newInstance("1.00", "EUR"));

        getBalance();

        SpanData span = theServerSpan();
        assertThat(span.getAttributes().get(GRPC_STATUS_CODE)).isEqualTo("OK");
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
    }

    /** A second observation of the same call would open its server span inside the first one. */
    @Test
    void aCallHasOneServerSpan() throws InterruptedException {
        when(ledgerService.getBalance(account)).thenReturn(Money.newInstance("1.00", "EUR"));

        getBalance();

        SpanContext parent = theServerSpan().getParentSpanContext();
        assertThat(parent.isValid() && !parent.isRemote())
                .as("the server span has a parent span in the ledger")
                .isFalse();
    }

    @Test
    void theServerSpanOfACallTheAdviceMapsRecordsItsStatus() throws InterruptedException {
        when(ledgerService.getBalance(account)).thenThrow(new AccountNotFoundException(account));

        assertThatThrownBy(this::getBalance).isInstanceOf(StatusRuntimeException.class);

        assertThat(theServerSpan().getAttributes().get(GRPC_STATUS_CODE)).isEqualTo("NOT_FOUND");
    }

    @Test
    void theServerSpanOfAnUnexpectedFailureRecordsInternalAndAnError() throws InterruptedException {
        when(ledgerService.getBalance(any())).thenThrow(new IllegalStateException("connection pool exhausted"));

        assertThatThrownBy(this::getBalance).isInstanceOf(StatusRuntimeException.class);

        SpanData span = theServerSpan();
        assertThat(span.getAttributes().get(GRPC_STATUS_CODE)).isEqualTo("INTERNAL");
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void theLineOfAnUnexpectedFailureCarriesTheTraceOfItsCall(CapturedOutput output) throws InterruptedException {
        when(ledgerService.getBalance(any())).thenThrow(new IllegalStateException("connection pool exhausted"));

        assertThatThrownBy(this::getBalance).isInstanceOf(StatusRuntimeException.class);

        Map<?, ?> line = Arrays.stream(output.getOut().split("\n"))
                .filter(text -> text.contains("rpc failed unexpectedly"))
                .<Map<?, ?>>map(text -> JsonMapper.builder().build().readValue(text, Map.class))
                .findFirst()
                .orElseThrow();
        assertThat(line.get("traceId")).isEqualTo(theServerSpan().getTraceId());
    }

    private void getBalance() {
        client.getBalance(
                GetBalanceRequest.newBuilder().setAccountId(account.toString()).build());
    }

    /** The server span may end just after the client has its answer. */
    private SpanData theServerSpan() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            var found = spans.endedSpans().stream()
                    .filter(span -> span.getKind() == SpanKind.SERVER)
                    .filter(span -> span.getName().equals(GET_BALANCE))
                    .findFirst();
            if (found.isPresent()) {
                return found.get();
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no server span of " + GET_BALANCE + " ended");
    }
}
