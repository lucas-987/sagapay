package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationResponse;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.config.LedgerProperties;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.orchestrator.security.LedgerContainer;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** No Spring context: a raw channel to the ledger container is all this needs. */
@Testcontainers
class LedgerFundsGrpcAdapterTest {

    private static final Network NETWORK = Network.newNetwork();

    @Container
    private static final PostgreSQLContainer LEDGER_POSTGRES = LedgerContainer.postgres(NETWORK);

    @Container
    private static final GenericContainer<?> LEDGER = LedgerContainer.create(NETWORK, LEDGER_POSTGRES);

    private static ManagedChannel channel;
    private static LedgerFundsGrpcAdapter adapter;
    private static UUID bobAccountId;
    private static UUID tomaszAccountId;

    @BeforeAll
    static void setUp() {
        channel = ManagedChannelBuilder.forAddress(LEDGER.getHost(), LEDGER.getMappedPort(9091))
                .usePlaintext()
                .build();
        adapter = new LedgerFundsGrpcAdapter(
                channel,
                new LedgerProperties(new LedgerProperties.Grpc(5000)),
                FixedLedgerTokenProvider.acceptedByTheLedger(),
                new LedgerRejectedCallTracer(Tracer.NOOP));

        bobAccountId = lookupAccountId("bob");
        tomaszAccountId = lookupAccountId("tomasz");
    }

    private static UUID lookupAccountId(String handle) {
        return LedgerContainer.lookupAccountId(LEDGER, handle);
    }

    @AfterAll
    static void tearDown() {
        if (channel != null) {
            channel.shutdownNow();
        }
    }

    @Test
    void reserveFundsRoundTripsToARealLedgerContainer() {
        // bob is seeded with 4.50 EUR.
        TransferReservationResult result = adapter.reserveFunds(
                UUID.randomUUID().toString(), bobAccountId, tomaszAccountId, Money.newInstance("1.00", "EUR"));

        assertThat(result).isInstanceOf(TransferReservationResult.Ok.class);
        assertThat(((TransferReservationResult.Ok) result).expiresAt()).isAfter(Instant.now());
    }

    @Test
    void anAnswerWithoutItsExpiryIsNotTakenForAReservation() throws Exception {
        String serverName = "ledger-without-expiry";
        Server server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(new LedgerServiceGrpc.LedgerServiceImplBase() {
                    @Override
                    public void reserveFunds(
                            ReserveFundsRequest request, StreamObserver<ReserveFundsResponse> responseObserver) {
                        responseObserver.onNext(ReserveFundsResponse.newBuilder()
                                .setStatus(ReserveFundsResponse.Status.STATUS_OK)
                                .setReservationId(UUID.randomUUID().toString())
                                .build());
                        responseObserver.onCompleted();
                    }
                })
                .build()
                .start();
        ManagedChannel inProcess =
                InProcessChannelBuilder.forName(serverName).directExecutor().build();
        try {
            LedgerFundsGrpcAdapter adapterOfAnOldLedger = new LedgerFundsGrpcAdapter(
                    inProcess,
                    new LedgerProperties(new LedgerProperties.Grpc(5000)),
                    new FixedLedgerTokenProvider("service-token"),
                    new LedgerRejectedCallTracer(Tracer.NOOP));

            assertThatThrownBy(() -> adapterOfAnOldLedger.reserveFunds(
                            UUID.randomUUID().toString(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            Money.newInstance("1.00", "EUR")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("without its expiry");
        } finally {
            inProcess.shutdownNow();
            server.shutdownNow();
        }
    }

    @ParameterizedTest(name = "status number {0} is read as {1}")
    @CsvSource({"0, STATUS_UNSPECIFIED", "99, UNRECOGNIZED"})
    void anUnknownStatusIsNotTakenForAnAnswer(int statusNumber, String readAs) throws Exception {
        String serverName = "ledger-with-unknown-status-" + statusNumber;
        Server server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(new LedgerServiceGrpc.LedgerServiceImplBase() {
                    @Override
                    public void reserveFunds(
                            ReserveFundsRequest request, StreamObserver<ReserveFundsResponse> responseObserver) {
                        responseObserver.onNext(ReserveFundsResponse.newBuilder()
                                .setStatusValue(statusNumber)
                                .build());
                        responseObserver.onCompleted();
                    }
                })
                .build()
                .start();
        ManagedChannel inProcess =
                InProcessChannelBuilder.forName(serverName).directExecutor().build();
        try {
            LedgerFundsGrpcAdapter adapterOfAnUnknownLedger = new LedgerFundsGrpcAdapter(
                    inProcess,
                    new LedgerProperties(new LedgerProperties.Grpc(5000)),
                    new FixedLedgerTokenProvider("service-token"),
                    new LedgerRejectedCallTracer(Tracer.NOOP));

            assertThatThrownBy(() -> adapterOfAnUnknownLedger.reserveFunds(
                            UUID.randomUUID().toString(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            Money.newInstance("1.00", "EUR")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unexpected ReserveFunds status: " + readAs);
        } finally {
            inProcess.shutdownNow();
            server.shutdownNow();
        }
    }

    @Test
    void postTransferWithoutAMatchingReservationIsARejectionNotAnOutage() {
        assertThatThrownBy(() -> adapter.postTransfer(
                        UUID.randomUUID().toString(), bobAccountId, tomaszAccountId, Money.newInstance("1.00", "EUR")))
                .isInstanceOfSatisfying(
                        LedgerRejectedException.class,
                        e -> assertThat(e.getRejection().ledgerStatus()).isEqualTo("NOT_FOUND"));
    }

    @Test
    void postTransferToTheReservedRecipientIsAccepted() {
        String transferId = UUID.randomUUID().toString();
        adapter.reserveFunds(transferId, bobAccountId, tomaszAccountId, Money.newInstance("1.00", "EUR"));

        assertThatCode(() -> adapter.postTransfer(
                        transferId, bobAccountId, tomaszAccountId, Money.newInstance("1.00", "EUR")))
                .doesNotThrowAnyException();
    }

    @Test
    void releaseReservationRoundTripsToARealLedgerContainer() {
        UUID transferId = UUID.randomUUID();
        TransferReservationResult result = adapter.reserveFunds(
                transferId.toString(), bobAccountId, tomaszAccountId, Money.newInstance("1.00", "EUR"));
        UUID reservationId = ((TransferReservationResult.Ok) result).reservationId();

        adapter.releaseReservation(transferId.toString(), reservationId);
        // The ledger answers success for a hold that is already released.
        adapter.releaseReservation(transferId.toString(), reservationId);
    }

    @ParameterizedTest
    @EnumSource(
            value = Status.Code.class,
            names = {"NOT_FOUND", "INVALID_ARGUMENT", "ALREADY_EXISTS"})
    void releaseReservationRefusalCodesBecomeALedgerRejection(Status.Code code) throws Exception {
        String serverName = "ledger-refusing-" + code;
        Server server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(new LedgerServiceGrpc.LedgerServiceImplBase() {
                    @Override
                    public void releaseReservation(
                            ReleaseReservationRequest request,
                            StreamObserver<ReleaseReservationResponse> responseObserver) {
                        responseObserver.onError(
                                code.toStatus().withDescription("refused").asRuntimeException());
                    }
                })
                .build()
                .start();
        ManagedChannel inProcess =
                InProcessChannelBuilder.forName(serverName).directExecutor().build();
        try {
            LedgerFundsGrpcAdapter refusing = new LedgerFundsGrpcAdapter(
                    inProcess,
                    new LedgerProperties(new LedgerProperties.Grpc(5000)),
                    new FixedLedgerTokenProvider("service-token"),
                    new LedgerRejectedCallTracer(Tracer.NOOP));

            assertThatThrownBy(
                            () -> refusing.releaseReservation(UUID.randomUUID().toString(), UUID.randomUUID()))
                    .isInstanceOfSatisfying(LedgerRejectedException.class, e -> {
                        assertThat(e.getRejection()).isEqualTo(new TransferSagaStep.Rejection(code.name(), "refused"));
                    });
        } finally {
            inProcess.shutdownNow();
            server.shutdownNow();
        }
    }
}
