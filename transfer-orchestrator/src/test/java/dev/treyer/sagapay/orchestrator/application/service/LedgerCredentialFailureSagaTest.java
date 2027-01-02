package dev.treyer.sagapay.orchestrator.application.service;

import com.google.protobuf.Timestamp;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.PostTransferRequest;
import dev.treyer.sagapay.ledger.v1.PostTransferResponse;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationResponse;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.in.scheduler.TransferResumptionJob;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.LedgerGrpcConnection;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.LedgerTokenProvider;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.LedgerTokenUnavailableException;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferJpaRepository;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;
import dev.treyer.sagapay.orchestrator.domain.ScreeningResult;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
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
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real ledger client and the real saga, against an in-process ledger and an identity provider
 * that the test breaks and repairs: a credential problem leaves the transfer where it was, and the
 * resumption job finishes it once the credential works.
 */
@Import({TestcontainersConfiguration.class, LedgerCredentialFailureSagaTest.CredentialConfig.class})
@SpringBootTest(
        properties = {
            "saga.expiry.interval-ms=3600000",
            "saga.resumption.interval-ms=3600000",
            "saga.resumption.grace-period-ms=0"
        })
class LedgerCredentialFailureSagaTest {

    /** How the credential is broken: no token from the identity provider, or a refusal of the ledger. */
    enum Breakage {
        TOKEN_NOT_OBTAINED,
        UNAUTHENTICATED,
        PERMISSION_DENIED
    }

    private static final String SERVICE_TOKEN = "Bearer service-token";

    @Autowired
    private TransferSagaService transferSagaService;

    @Autowired
    private TransferResumptionJob resumptionJob;

    @Autowired
    private TransferJpaRepository transferRepository;

    @Autowired
    private TransferSagaStepStorePort transferSagaStepStore;

    @Autowired
    private TransferSagaTransitionWriter writer;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private CredentialConfig.Credential credential;

    @Autowired
    private CredentialConfig.RecordingLedger ledger;

    @BeforeEach
    void cleanSlate() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        circuitBreakerRegistry.circuitBreaker("ledger").reset();
        credential.works();
        ledger.clear();
    }

    private Transfer initiate() {
        return transferSagaService
                .initiateTransfer(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Money.newInstance("80.00", "EUR"),
                        UUID.randomUUID(),
                        null)
                .transfer();
    }

    private Transfer reload(Transfer transfer) {
        return transferRepository.findById(transfer.getId()).orElseThrow();
    }

    private List<String> eventTypes(Transfer transfer) {
        return jdbcTemplate.queryForList(
                "select event_type from outbox where aggregate_id = ? order by created_at",
                String.class,
                transfer.getId());
    }

    private List<String> steps(Transfer transfer) {
        return transferSagaStepStore.listStepsOfTransfer(transfer.getId()).stream()
                .map(step -> step.getName() + " " + step.getOutcome())
                .toList();
    }

    @ParameterizedTest(name = "{0} on the reservation: the transfer waits, then recovery reserves it")
    @EnumSource(Breakage.class)
    @DisplayName("A credential failure on the reservation leaves the transfer for recovery")
    void aCredentialFailureOnTheReservationLeavesTheTransferForRecovery(Breakage breakage) {
        Transfer transfer = initiate();
        credential.breaks(breakage);

        transferSagaService.advanceTransfer(transfer.getId());

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.INITIATED);
        assertThat(eventTypes(transfer)).containsExactly("TransferInitiated.v1");
        assertThat(ledger.reservations()).isEmpty();

        credential.works();
        circuitBreakerRegistry.circuitBreaker("ledger").reset();
        resumptionJob.resumeStuckTransfers();

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.SCREENING);
        assertThat(eventTypes(transfer)).containsExactly("TransferInitiated.v1", "FundsReserved.v1");
        assertThat(ledger.reservations()).hasSize(1);
        assertThat(ledger.authorizationsOfAcceptedCalls()).containsOnly(SERVICE_TOKEN);
    }

    @ParameterizedTest(
            name = "{0} on the posting: the transfer stays cleared with its money held, then recovery posts it")
    @EnumSource(Breakage.class)
    @DisplayName("A credential failure on the posting keeps the reservation until recovery posts")
    void aCredentialFailureOnThePostingKeepsTheReservationUntilRecoveryPosts(Breakage breakage) {
        Transfer transfer = initiate();
        transferSagaService.advanceTransfer(transfer.getId());
        credential.breaks(breakage);

        transferSagaService.applyScreeningResult(new ScreeningResult(
                UUID.randomUUID(), transfer.getId(), ScreeningDecision.CLEARED, new BigDecimal("0.1500"), List.of()));

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.CLEARED);
        assertThat(ledger.posts()).isEmpty();
        assertThat(ledger.releases()).isEmpty();

        credential.works();
        circuitBreakerRegistry.circuitBreaker("ledger").reset();
        resumptionJob.resumeStuckTransfers();

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.POSTED);
        assertThat(ledger.posts()).hasSize(1);
        assertThat(ledger.releases()).isEmpty();
    }

    @ParameterizedTest(
            name = "{0} on the expiry job's release: the release stays pending, then recovery releases the funds")
    @EnumSource(Breakage.class)
    @DisplayName("A credential failure on the expiry job's release stays pending until recovery releases")
    void aCredentialFailureOnTheExpiryJobsReleaseStaysPendingUntilRecoveryReleases(Breakage breakage) {
        Transfer transfer = initiate();
        transferSagaService.advanceTransfer(transfer.getId());
        jdbcTemplate.update("""
                update saga_steps set deadline = now() - make_interval(secs => 1)
                where transfer_id = ? and step = 'SCREEN'
                """, transfer.getId());
        credential.breaks(breakage);

        transferSagaService.expireOverdueTransfers();

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(steps(transfer)).last().isEqualTo("RELEASE RETRY");
        assertThat(ledger.releases()).isEmpty();

        credential.works();
        circuitBreakerRegistry.circuitBreaker("ledger").reset();
        resumptionJob.resumeStuckTransfers();

        assertThat(steps(transfer)).last().isEqualTo("RELEASE COMPENSATED");
        assertThat(ledger.releases()).hasSize(1);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CredentialConfig {

        /** What the identity provider and the ledger do about the credential, set by the test. */
        static final class Credential implements LedgerTokenProvider {

            private volatile Breakage breakage;

            void breaks(Breakage breakage) {
                this.breakage = breakage;
            }

            void works() {
                this.breakage = null;
            }

            Breakage breakage() {
                return breakage;
            }

            @Override
            public String token() {
                if (breakage == Breakage.TOKEN_NOT_OBTAINED) {
                    throw new LedgerTokenUnavailableException("token endpoint unreachable");
                }
                return "service-token";
            }

            @Override
            public void drop() {}

            @Override
            public void renewCertificate() {}
        }

        /** An in-process ledger that records what reaches its handlers, and refuses as the test says. */
        static final class RecordingLedger {

            private final List<String> reservations = new CopyOnWriteArrayList<>();
            private final List<String> posts = new CopyOnWriteArrayList<>();
            private final List<String> releases = new CopyOnWriteArrayList<>();
            private final List<String> authorizations = new CopyOnWriteArrayList<>();

            void clear() {
                reservations.clear();
                posts.clear();
                releases.clear();
                authorizations.clear();
            }

            List<String> reservations() {
                return reservations;
            }

            List<String> posts() {
                return posts;
            }

            List<String> releases() {
                return releases;
            }

            List<String> authorizationsOfAcceptedCalls() {
                return new ArrayList<>(authorizations);
            }
        }

        @Bean
        @Primary
        Credential credential() {
            return new Credential();
        }

        @Bean
        RecordingLedger recordingLedger() {
            return new RecordingLedger();
        }

        @Bean(destroyMethod = "shutdownNow")
        Server inProcessLedger(RecordingLedger recording, Credential credential) throws Exception {
            ServerInterceptor refuse = new ServerInterceptor() {
                @Override
                public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                        ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                    Breakage breakage = credential.breakage();
                    if (breakage == Breakage.UNAUTHENTICATED || breakage == Breakage.PERMISSION_DENIED) {
                        call.close(Status.fromCode(Status.Code.valueOf(breakage.name())), new Metadata());
                        return new ServerCall.Listener<>() {};
                    }
                    recording.authorizations.add(
                            headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)));
                    return next.startCall(call, headers);
                }
            };
            return InProcessServerBuilder.forName("credential-saga-ledger")
                    .directExecutor()
                    .addService(ServerInterceptors.intercept(
                            new LedgerServiceGrpc.LedgerServiceImplBase() {
                                @Override
                                public void reserveFunds(
                                        ReserveFundsRequest request,
                                        StreamObserver<ReserveFundsResponse> responseObserver) {
                                    recording.reservations.add(request.getTransferId());
                                    responseObserver.onNext(ReserveFundsResponse.newBuilder()
                                            .setStatus(ReserveFundsResponse.Status.STATUS_OK)
                                            .setReservationId(UUID.randomUUID().toString())
                                            .setExpiresAt(Timestamp.newBuilder()
                                                    .setSeconds(Instant.now().getEpochSecond() + 300))
                                            .build());
                                    responseObserver.onCompleted();
                                }

                                @Override
                                public void postTransfer(
                                        PostTransferRequest request,
                                        StreamObserver<PostTransferResponse> responseObserver) {
                                    recording.posts.add(request.getTransferId());
                                    responseObserver.onNext(PostTransferResponse.getDefaultInstance());
                                    responseObserver.onCompleted();
                                }

                                @Override
                                public void releaseReservation(
                                        ReleaseReservationRequest request,
                                        StreamObserver<ReleaseReservationResponse> responseObserver) {
                                    recording.releases.add(request.getTransferId());
                                    responseObserver.onNext(ReleaseReservationResponse.getDefaultInstance());
                                    responseObserver.onCompleted();
                                }
                            },
                            refuse))
                    .build()
                    .start();
        }

        @Bean(destroyMethod = "shutdownNow")
        ManagedChannel inProcessLedgerChannel(Server inProcessLedger) {
            return InProcessChannelBuilder.forName("credential-saga-ledger")
                    .directExecutor()
                    .build();
        }

        @Bean
        @Primary
        LedgerGrpcConnection inProcessLedgerConnection(ManagedChannel inProcessLedgerChannel) {
            return new LedgerGrpcConnection(inProcessLedgerChannel);
        }
    }
}
