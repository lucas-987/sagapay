package dev.treyer.sagapay.orchestrator.application.service;

import com.google.protobuf.Timestamp;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.adapter.in.scheduler.TransferResumptionJob;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.LedgerTokenProvider;
import dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres.TransferJpaRepository;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerCredentials;
import io.grpc.TlsServerCredentials;
import io.grpc.stub.StreamObserver;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real ledger client, as the shipped settings configure it, against a ledger whose TLS the test
 * breaks and repairs on one address: a TLS failure leaves the transfer where it was, and the
 * resumption job finishes it once the connection works.
 */
@Import({TestcontainersConfiguration.class, LedgerTlsFailureSagaTest.TokenConfig.class})
@SpringBootTest(
        properties = {
            "saga.expiry.interval-ms=3600000",
            "saga.resumption.interval-ms=3600000",
            "saga.resumption.grace-period-ms=0",
            "ledger.grpc.deadline-ms=5000"
        })
class LedgerTlsFailureSagaTest {

    /** What is wrong between the two services. */
    enum Breakage {
        ANOTHER_NAME,
        CERTIFICATE_OF_ANOTHER_AUTHORITY,
        EXPIRED_CERTIFICATE,
        CLIENT_CERTIFICATE_REFUSED,
        NO_TLS,
        CLOSED_DURING_NEGOTIATION
    }

    private static final int PORT = freePort();

    private static final List<String> RESERVATIONS = new CopyOnWriteArrayList<>();

    @TempDir
    private static Path issued;

    private static Path ledger;
    private static Path anotherName;
    private static Path anotherAuthority;
    private static Path ofAnotherAuthority;
    private static Path expired;

    private Server server;
    private ServerSocket closingSocket;

    @Autowired
    private TransferSagaService transferSagaService;

    @Autowired
    private TransferResumptionJob resumptionJob;

    @Autowired
    private TransferJpaRepository transferRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @DynamicPropertySource
    static void ledgerAddress(DynamicPropertyRegistry registry) {
        registry.add("spring.grpc.client.channel.ledger.target", () -> "static://localhost:" + PORT);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path serverCertificate(Path authority, String directory, String names, int days) {
        return TestCertificates.issue(
                authority, issued.resolve(directory), "ledger-accounts-service", "serverAuth", names, days);
    }

    @BeforeAll
    static void issueCertificates() {
        Path other = issued.resolve("other");
        TestCertificates.generate(other);
        String loopback = "DNS:localhost,IP:127.0.0.1";
        ledger = serverCertificate(TestCertificates.shared(), "ledger", loopback, 1);
        anotherName = serverCertificate(TestCertificates.shared(), "another-name", "DNS:another-ledger", 1);
        ofAnotherAuthority = serverCertificate(other, "another-authority", loopback, 1);
        expired = serverCertificate(TestCertificates.shared(), "expired", loopback, -1);
        anotherAuthority = other.resolve("ca");
    }

    @BeforeEach
    void cleanSlate() {
        jdbcTemplate.update("delete from saga_steps");
        jdbcTemplate.update("delete from transfers");
        circuitBreakerRegistry.circuitBreaker("ledger").reset();
        RESERVATIONS.clear();
    }

    @AfterEach
    void stopLedger() throws Exception {
        stop();
    }

    private void stop() throws Exception {
        if (server != null) {
            server.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
            server = null;
        }
        if (closingSocket != null) {
            closingSocket.close();
            closingSocket = null;
        }
    }

    private void start(ServerCredentials credentials) throws IOException {
        server = Grpc.newServerBuilderForPort(PORT, credentials)
                .addService(new RecordingLedger())
                .build()
                .start();
    }

    private static ServerCredentials mutualTls(Path certificate, Path clientAuthority) throws IOException {
        return TlsServerCredentials.newBuilder()
                .keyManager(
                        certificate.resolve("tls.crt").toFile(),
                        certificate.resolve("tls.key").toFile())
                .trustManager(clientAuthority.resolve("ca.crt").toFile())
                .clientAuth(TlsServerCredentials.ClientAuth.REQUIRE)
                .build();
    }

    private void startBroken(Breakage breakage) throws IOException {
        Path authority = TestCertificates.shared().resolve("ca");
        switch (breakage) {
            case ANOTHER_NAME -> start(mutualTls(anotherName, authority));
            case CERTIFICATE_OF_ANOTHER_AUTHORITY -> start(mutualTls(ofAnotherAuthority, authority));
            case EXPIRED_CERTIFICATE -> start(mutualTls(expired, authority));
            case CLIENT_CERTIFICATE_REFUSED -> start(mutualTls(ledger, anotherAuthority));
            case NO_TLS -> start(InsecureServerCredentials.create());
            case CLOSED_DURING_NEGOTIATION -> startClosingEveryConnection();
        }
    }

    /** What a mesh that refuses a connection does: it is accepted, then closed during the handshake. */
    private void startClosingEveryConnection() throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(PORT));
        closingSocket = socket;
        Thread.ofVirtual().start(() -> {
            while (!socket.isClosed()) {
                try (Socket connection = socket.accept()) {
                    connection.getInputStream().read();
                } catch (IOException e) {
                    // The test closed the socket, or the client the connection.
                }
            }
        });
    }

    private Transfer reload(Transfer transfer) {
        return transferRepository.findById(transfer.getId()).orElseThrow();
    }

    @ParameterizedTest(name = "{0}: the transfer waits, then recovery reserves it")
    @EnumSource(Breakage.class)
    @DisplayName("A TLS failure is an outage that the transfer survives")
    void aTlsFailureLeavesTheTransferForRecovery(Breakage breakage) throws Exception {
        Transfer transfer = transferSagaService
                .initiateTransfer(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Money.newInstance("80.00", "EUR"),
                        UUID.randomUUID(),
                        null)
                .transfer();
        startBroken(breakage);

        transferSagaService.advanceTransfer(transfer.getId());

        assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.INITIATED);
        assertThat(RESERVATIONS).isEmpty();
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("ledger");
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);

        stop();
        start(mutualTls(ledger, TestCertificates.shared().resolve("ca")));

        // The channel waits a growing delay before it connects again.
        Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            breaker.reset();
            resumptionJob.resumeStuckTransfers();
            assertThat(reload(transfer).getStatus()).isEqualTo(TransferStatus.SCREENING);
        });
        assertThat(RESERVATIONS).containsExactly(transfer.getId().toString());
    }

    private static final class RecordingLedger extends LedgerServiceGrpc.LedgerServiceImplBase {

        @Override
        public void reserveFunds(ReserveFundsRequest request, StreamObserver<ReserveFundsResponse> responseObserver) {
            RESERVATIONS.add(request.getTransferId());
            responseObserver.onNext(ReserveFundsResponse.newBuilder()
                    .setStatus(ReserveFundsResponse.Status.STATUS_OK)
                    .setReservationId(UUID.randomUUID().toString())
                    .setExpiresAt(
                            Timestamp.newBuilder().setSeconds(Instant.now().getEpochSecond() + 300))
                    .build());
            responseObserver.onCompleted();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TokenConfig {

        @Bean
        @Primary
        LedgerTokenProvider serviceToken() {
            return new LedgerTokenProvider() {
                @Override
                public String token() {
                    return "service-token";
                }

                @Override
                public void drop() {}

                @Override
                public void renewCertificate() {}
            };
        }
    }
}
