package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.application.service.LedgerService;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.security.TestJwtConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.PostTransferRequest;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * An exception no handler of the ledger expects ends the call {@code INTERNAL}, with none of
 * its message, and is logged once with the RPC it came from: the orchestrator reads that
 * status as a refusal, so the line is what an operator has to find the cause.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@AutoConfigureTestGrpcTransport
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class, TestGrpcCertificateConfiguration.class})
class LedgerGrpcUnexpectedFailureTest {

    private static final String SERVICE = "sagapay.ledger.v1.LedgerService";

    private static final String INTERNAL_DETAIL = "connection pool exhausted";

    private static final String ACCOUNT = UUID.randomUUID().toString();

    private static final Money AMOUNT =
            Money.newBuilder().setCurrency("EUR").setAmount("1.00").build();

    /** One bean serves every use case of the ledger, so it is the one to replace. */
    @MockitoBean
    private LedgerService ledgerService;

    @Autowired
    private GrpcChannelFactory channelFactory;

    private LedgerServiceGrpc.LedgerServiceBlockingStub client;

    @BeforeEach
    void setUp() {
        client = LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                .withInterceptors(TestTokens.serviceCredentials());
    }

    static Stream<Arguments> unexpectedFailures() {
        return Stream.of(
                Arguments.of("ReserveFunds", new IllegalStateException(INTERNAL_DETAIL)),
                Arguments.of("PostTransfer", new IllegalStateException(INTERNAL_DETAIL)),
                Arguments.of("ReleaseReservation", new IllegalStateException(INTERNAL_DETAIL)),
                Arguments.of("GetBalance", new IllegalStateException(INTERNAL_DETAIL)),
                Arguments.of("GetBalance", new IllegalArgumentException(INTERNAL_DETAIL)),
                Arguments.of("GetBalance", new AssertionError(INTERNAL_DETAIL)));
    }

    @ParameterizedTest(name = "{1} in {0} ends the call INTERNAL without its message and is logged once")
    @MethodSource("unexpectedFailures")
    void anUnexpectedFailureEndsTheCallInternalAndIsLoggedOnce(
            String method, Throwable failure, CapturedOutput output) {
        makeRpcThrow(method, failure);

        assertThatThrownBy(() -> callRpc(method)).isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
            assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INTERNAL);
            assertThat(e.getStatus().getDescription()).isNull();
            assertThat(e).hasMessage("INTERNAL");
        });

        Map<?, ?> line = theOnlyUnexpectedFailureLogged(output);
        assertThat(line.get("level")).isEqualTo("ERROR");
        assertThat(line.get("rpc.service")).isEqualTo(SERVICE);
        assertThat(line.get("rpc.method")).isEqualTo(method);
        // The cause is only in the log: its type and message are what the operator needs.
        assertThat((String) line.get("stack_trace"))
                .startsWith(failure.getClass().getName() + ": " + INTERNAL_DETAIL);
    }

    static Stream<Arguments> transientDatabaseFailures() {
        return Stream.of(
                Arguments.of(new CannotAcquireLockException(INTERNAL_DETAIL)),
                Arguments.of(new QueryTimeoutException(INTERNAL_DETAIL)),
                Arguments.of(new DataAccessResourceFailureException(INTERNAL_DETAIL)),
                Arguments.of(new CannotCreateTransactionException(INTERNAL_DETAIL)),
                Arguments.of(new TransactionSystemException(INTERNAL_DETAIL)));
    }

    /** The database is not there for now: the caller retries, which is what UNAVAILABLE tells it. */
    @ParameterizedTest(name = "{0} ends the call UNAVAILABLE without its message and is not logged as a failure")
    @MethodSource("transientDatabaseFailures")
    void aTransientDatabaseFailureEndsTheCallUnavailable(RuntimeException failure, CapturedOutput output) {
        makeRpcThrow("GetBalance", failure);

        assertThatThrownBy(() -> callRpc("GetBalance")).isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
            assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE);
            assertThat(e.getStatus().getDescription()).isNull();
        });

        assertThat(output.getOut()).doesNotContain("rpc failed unexpectedly");
    }

    @Test
    void aFailureAHandlerMapsIsNotLogged(CapturedOutput output) {
        UUID unknown = UUID.randomUUID();
        when(ledgerService.getBalance(any())).thenThrow(new AccountNotFoundException(unknown));

        assertThatThrownBy(() -> callRpc("GetBalance")).isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
            assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND);
            assertThat(e.getStatus().getDescription()).isEqualTo("unknown account " + unknown);
        });

        assertThat(output.getOut()).doesNotContain("rpc failed unexpectedly");
    }

    private void makeRpcThrow(String method, Throwable failure) {
        switch (method) {
            case "ReserveFunds" ->
                when(ledgerService.reserveFunds(any(), any(), any(), any())).thenThrow(failure);
            case "PostTransfer" -> doThrow(failure).when(ledgerService).postTransfer(any(), any(), any(), any());
            case "ReleaseReservation" -> doThrow(failure).when(ledgerService).releaseReservation(any(), any());
            case "GetBalance" -> when(ledgerService.getBalance(any())).thenThrow(failure);
            default -> throw new IllegalArgumentException(method);
        }
    }

    private void callRpc(String method) {
        switch (method) {
            case "ReserveFunds" ->
                client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(ACCOUNT)
                        .setToAccountId(ACCOUNT)
                        .setAmount(AMOUNT)
                        .build());
            case "PostTransfer" ->
                client.postTransfer(PostTransferRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(ACCOUNT)
                        .setToAccountId(ACCOUNT)
                        .setAmount(AMOUNT)
                        .build());
            case "ReleaseReservation" ->
                client.releaseReservation(ReleaseReservationRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setReservationId(UUID.randomUUID().toString())
                        .build());
            case "GetBalance" ->
                client.getBalance(
                        GetBalanceRequest.newBuilder().setAccountId(ACCOUNT).build());
            default -> throw new IllegalArgumentException(method);
        }
    }

    private static Map<?, ?> theOnlyUnexpectedFailureLogged(CapturedOutput output) {
        List<Map<?, ?>> lines = Arrays.stream(output.getOut().split("\n"))
                .filter(line -> line.contains("rpc failed unexpectedly"))
                .<Map<?, ?>>map(line -> JsonMapper.builder().build().readValue(line, Map.class))
                .toList();
        assertThat(lines).hasSize(1);
        return lines.get(0);
    }
}
