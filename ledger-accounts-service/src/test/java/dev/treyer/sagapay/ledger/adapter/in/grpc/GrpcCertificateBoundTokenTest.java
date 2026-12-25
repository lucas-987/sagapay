package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.ReservationJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.domain.ReservationStatus;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.PostTransferRequest;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The gRPC port accepts a token only from the client whose certificate it is bound to. Every call
 * goes over mutual TLS, with a certificate of the trusted authority.
 */
@SpringBootTest(properties = "spring.grpc.server.port=0")
@Import(TestcontainersConfiguration.class)
class GrpcCertificateBoundTokenTest {

    private static final KeySetServer IDENTITY_PROVIDER = new KeySetServer();

    @TempDir
    private static Path issued;

    private static Path orchestrator;

    /** Valid, of the same authority and with the same subject as the orchestrator's. */
    private static Path otherCertificate;

    @DynamicPropertySource
    static void identityProvider(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY_PROVIDER::url);
    }

    @BeforeAll
    static void issueCertificates() {
        orchestrator = TestCertificates.shared().resolve("transfer-orchestrator");
        otherCertificate = TestCertificates.issue(
                TestCertificates.shared(),
                issued.resolve("other"),
                "transfer-orchestrator",
                "clientAuth",
                "DNS:transfer-orchestrator",
                1);
    }

    @AfterAll
    static void stopIdentityProvider() {
        IDENTITY_PROVIDER.stop();
    }

    @LocalGrpcServerPort
    private int port;

    @Autowired
    private AccountJpaRepository accounts;

    @Autowired
    private ReservationJpaRepository reservations;

    private UUID newAccount(String balance) {
        return accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", new BigDecimal(balance)))
                .getId();
    }

    private void call(Path certificates, String token, Consumer<LedgerServiceGrpc.LedgerServiceBlockingStub> rpc) {
        ManagedChannel channel;
        try {
            channel = Grpc.newChannelBuilder(
                            "localhost:" + port,
                            TlsChannelCredentials.newBuilder()
                                    .trustManager(certificates.resolve("ca.crt").toFile())
                                    .keyManager(
                                            certificates.resolve("tls.crt").toFile(),
                                            certificates.resolve("tls.key").toFile())
                                    .build())
                    // The certificate of the stack names the ledger's Compose service only.
                    .overrideAuthority("ledger-accounts-service")
                    .build();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        try {
            rpc.accept(LedgerServiceGrpc.newBlockingStub(channel)
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(10, TimeUnit.SECONDS));
        } finally {
            channel.shutdownNow();
        }
    }

    private static ReserveFundsRequest reservationOf(String transferId, UUID from, UUID to) {
        return ReserveFundsRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(from.toString())
                .setToAccountId(to.toString())
                .setAmount(
                        Money.newBuilder().setCurrency("EUR").setAmount("40.00").build())
                .build();
    }

    private void assertRefused(
            Path certificates, String token, Consumer<LedgerServiceGrpc.LedgerServiceBlockingStub> rpc) {
        assertThatThrownBy(() -> call(certificates, token, rpc))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
                    assertThat(e.getStatus().getDescription()).isEqualTo("Authentication failed");
                });
    }

    private void assertReservationRefused(Path certificates, String token) {
        UUID from = newAccount("100.0000");
        UUID to = newAccount("0.0000");
        String transferId = UUID.randomUUID().toString();

        assertRefused(certificates, token, stub -> stub.reserveFunds(reservationOf(transferId, from, to)));

        assertThat(reservations.findByTransferId(transferId)).isEmpty();
        assertThat(accounts.findById(from).orElseThrow().getBalance()).isEqualByComparingTo("100.0000");
        assertThat(reservations.sumAmountByAccountIdAndStatus(from, ReservationStatus.ACTIVE))
                .isEqualByComparingTo("0");
    }

    @Test
    void aTokenBoundToTheCertificateOfTheConnectionReachesTheRpc() {
        String transferId = UUID.randomUUID().toString();
        UUID from = newAccount("100.0000");
        UUID to = newAccount("0.0000");

        call(
                orchestrator,
                TestTokens.serviceToken().build(),
                stub -> assertThat(stub.reserveFunds(reservationOf(transferId, from, to))
                                .getStatus())
                        .isEqualTo(ReserveFundsResponse.Status.STATUS_OK));

        assertThat(reservations.findByTransferId(transferId)).isPresent();
    }

    @Test
    void aTokenPresentedWithAnotherCertificateOfTheAuthorityIsRefused() {
        assertReservationRefused(otherCertificate, TestTokens.serviceToken().build());
    }

    static Stream<Arguments> tokensNotBoundToTheCertificate() {
        return Stream.of(
                Arguments.of("no cnf claim", null),
                Arguments.of("an empty cnf claim", Map.of()),
                Arguments.of("a cnf claim with another member only", Map.of("jkt", "key-thumbprint")),
                Arguments.of("an empty fingerprint", Map.of("x5t#S256", "")),
                Arguments.of("a fingerprint that is not one", Map.of("x5t#S256", "not a fingerprint")),
                Arguments.of("a fingerprint that is not a string", Map.of("x5t#S256", 42)),
                Arguments.of("a cnf claim that is not an object", "x5t#S256"));
    }

    @ParameterizedTest(name = "a token with {0} is refused and nothing is written")
    @MethodSource("tokensNotBoundToTheCertificate")
    void aTokenNotBoundToTheCertificateIsRefused(String ignoredName, Object confirmation) {
        assertReservationRefused(
                orchestrator, TestTokens.token().confirmation(confirmation).build());
    }

    @Test
    void anExpiredTokenBoundToTheCertificateIsRefused() {
        assertReservationRefused(
                orchestrator, TestTokens.serviceToken().expired().build());
    }

    /** A token that is not bound is refused as such, whatever else it lacks. */
    @Test
    void aTokenWithoutABindingNorTheScopeIsRefusedAsUnauthenticated() {
        assertReservationRefused(
                orchestrator, TestTokens.token().scope("openid").build());
    }

    enum OtherMethod {
        POST_TRANSFER,
        RELEASE_RESERVATION,
        GET_BALANCE
    }

    @ParameterizedTest(name = "{0} refuses a token presented with another certificate")
    @EnumSource(OtherMethod.class)
    void everyOtherMethodRefusesATokenPresentedWithAnotherCertificate(OtherMethod method) {
        String transferId = UUID.randomUUID().toString();
        UUID from = newAccount("100.0000");
        UUID to = newAccount("0.0000");
        String token = TestTokens.serviceToken().build();
        call(orchestrator, token, stub -> stub.reserveFunds(reservationOf(transferId, from, to)));

        assertRefused(otherCertificate, token, stub -> {
            switch (method) {
                case POST_TRANSFER ->
                    stub.postTransfer(PostTransferRequest.newBuilder()
                            .setTransferId(transferId)
                            .build());
                case RELEASE_RESERVATION ->
                    stub.releaseReservation(ReleaseReservationRequest.newBuilder()
                            .setTransferId(transferId)
                            .build());
                case GET_BALANCE ->
                    stub.getBalance(GetBalanceRequest.newBuilder()
                            .setAccountId(from.toString())
                            .build());
            }
        });

        assertThat(reservations.findByTransferId(transferId).orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.ACTIVE);
        assertThat(accounts.findById(from).orElseThrow().getBalance()).isEqualByComparingTo("100.0000");
        assertThat(accounts.findById(to).orElseThrow().getBalance()).isEqualByComparingTo("0");
    }
}
