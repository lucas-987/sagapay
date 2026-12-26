package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.config.LedgerProperties;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * How the status of the ledger's answer is read, whichever call it answers: the statuses
 * the ledger gives for a request or a failure of its own are definitive refusals, every
 * other one is an outage.
 */
class LedgerStatusClassificationTest {

    /** One ledger call, by the RPC it makes. */
    private enum Rpc {
        RESERVE_FUNDS(adapter ->
                adapter.reserveFunds("t-1", UUID.randomUUID(), UUID.randomUUID(), Money.newInstance("1.00", "EUR"))),
        POST_TRANSFER(adapter ->
                adapter.postTransfer("t-1", UUID.randomUUID(), UUID.randomUUID(), Money.newInstance("1.00", "EUR"))),
        RELEASE_RESERVATION(adapter -> adapter.releaseReservation("t-1", UUID.randomUUID()));

        private final Consumer<LedgerFundsGrpcAdapter> call;

        Rpc(Consumer<LedgerFundsGrpcAdapter> call) {
            this.call = call;
        }
    }

    private Status answer;
    private Server server;
    private ManagedChannel channel;
    private LedgerFundsGrpcAdapter adapter;

    @BeforeEach
    void startLedger() throws Exception {
        String name = "ledger-" + UUID.randomUUID();
        ServerInterceptor answerWithTheStatus = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                    ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                call.close(answer, new Metadata());
                return new ServerCall.Listener<>() {};
            }
        };
        server = InProcessServerBuilder.forName(name)
                .directExecutor()
                .addService(ServerInterceptors.intercept(
                        new LedgerServiceGrpc.LedgerServiceImplBase() {}, answerWithTheStatus))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        adapter = new LedgerFundsGrpcAdapter(
                new LedgerGrpcConnection(channel),
                new LedgerProperties(new LedgerProperties.Grpc(5000)),
                new FixedLedgerTokenProvider("service-token"),
                new LedgerRejectedCallTracer(Tracer.NOOP));
    }

    @AfterEach
    void stopLedger() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    static Stream<Arguments> definitiveRefusals() {
        return Stream.of(Rpc.values())
                .flatMap(rpc -> Stream.of(
                                Status.Code.NOT_FOUND,
                                Status.Code.INVALID_ARGUMENT,
                                Status.Code.ALREADY_EXISTS,
                                Status.Code.INTERNAL)
                        .map(code -> Arguments.of(rpc, code)));
    }

    @ParameterizedTest(name = "{0} answered {1} is a definitive refusal")
    @MethodSource("definitiveRefusals")
    void aStatusOfARefusalIsALedgerRejection(Rpc rpc, Status.Code code) {
        answer = code.toStatus();

        assertThatThrownBy(() -> rpc.call.accept(adapter))
                .isInstanceOfSatisfying(
                        LedgerRejectedException.class,
                        e -> assertThat(e.getRejection()).isEqualTo(new TransferSagaStep.Rejection(code.name(), null)));
    }

    static Stream<Arguments> outages() {
        return Stream.of(Rpc.values())
                .flatMap(rpc -> Stream.of(Status.Code.UNKNOWN, Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED)
                        .map(code -> Arguments.of(rpc, code)));
    }

    @ParameterizedTest(name = "{0} answered {1} is an outage")
    @MethodSource("outages")
    void anyOtherStatusIsALedgerOutage(Rpc rpc, Status.Code code) {
        answer = code.toStatus();

        assertThatThrownBy(() -> rpc.call.accept(adapter)).isInstanceOf(LedgerUnavailableException.class);
    }
}
