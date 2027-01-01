package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.ReservationJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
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
import org.junit.jupiter.params.provider.EnumSource;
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
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The gRPC port only admits a client that presents a certificate of the trusted authority. Every
 * call carries a token the API accepts, bound to the certificate the client presents when it presents
 * one, so that only the connection differs.
 */
@SpringBootTest(properties = "spring.grpc.server.port=0")
@Import(TestcontainersConfiguration.class)
class GrpcMutualTlsTest {

    private static final KeySetServer IDENTITY_PROVIDER = new KeySetServer();

    @TempDir
    private static Path issued;

    /** What the client presents, and trusts. */
    enum Refused {
        NO_TLS,
        NO_CLIENT_CERTIFICATE,
        CERTIFICATE_OF_ANOTHER_AUTHORITY,
        EXPIRED_CERTIFICATE
    }

    private static Path anotherAuthority;
    private static Path expired;

    @DynamicPropertySource
    static void identityProvider(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY_PROVIDER::url);
    }

    @BeforeAll
    static void issueRefusedCertificates() {
        anotherAuthority = issued.resolve("another");
        TestCertificates.generate(anotherAuthority);
        expired = TestCertificates.issue(
                TestCertificates.shared(),
                issued.resolve("expired"),
                "transfer-orchestrator",
                "clientAuth",
                "DNS:transfer-orchestrator",
                -1);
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

    /** The client trusts the authority of the ledger's certificate, whatever it presents itself. */
    private static TlsChannelCredentials.Builder trustingTheLedger() {
        try {
            return TlsChannelCredentials.newBuilder()
                    .trustManager(TestCertificates.shared().resolve("ca/ca.crt").toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ChannelCredentials presenting(Path certificates) {
        try {
            return trustingTheLedger()
                    .keyManager(
                            certificates.resolve("tls.crt").toFile(),
                            certificates.resolve("tls.key").toFile())
                    .build();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path orchestrator() {
        return TestCertificates.shared().resolve("transfer-orchestrator");
    }

    private static ChannelCredentials credentialsOf(Refused client) {
        return switch (client) {
            case NO_TLS -> InsecureChannelCredentials.create();
            case NO_CLIENT_CERTIFICATE -> trustingTheLedger().build();
            case CERTIFICATE_OF_ANOTHER_AUTHORITY, EXPIRED_CERTIFICATE -> presenting(certificatesOf(client));
        };
    }

    /** Whose certificate the token is bound to: the one presented, if the client presents one. */
    private static Path certificatesOf(Refused client) {
        return switch (client) {
            case NO_TLS, NO_CLIENT_CERTIFICATE -> orchestrator();
            case CERTIFICATE_OF_ANOTHER_AUTHORITY -> anotherAuthority.resolve("transfer-orchestrator");
            case EXPIRED_CERTIFICATE -> expired;
        };
    }

    private ReserveFundsResponse reserve(
            ChannelCredentials credentials,
            Path boundCertificates,
            String transferId,
            UUID fromAccountId,
            UUID toAccountId) {
        ManagedChannel channel = Grpc.newChannelBuilder("localhost:" + port, credentials)
                // The certificate of the stack names the ledger's Compose service only.
                .overrideAuthority("ledger-accounts-service")
                .build();
        Metadata headers = new Metadata();
        headers.put(
                Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                "Bearer "
                        + TestTokens.token()
                                .boundToCertificate(TestCertificates.thumbprint(boundCertificates))
                                .build());
        try {
            return LedgerServiceGrpc.newBlockingStub(channel)
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(10, TimeUnit.SECONDS)
                    .reserveFunds(ReserveFundsRequest.newBuilder()
                            .setTransferId(transferId)
                            .setFromAccountId(fromAccountId.toString())
                            .setToAccountId(toAccountId.toString())
                            .setAmount(Money.newBuilder()
                                    .setCurrency("EUR")
                                    .setAmount("40.00")
                                    .build())
                            .build());
        } finally {
            channel.shutdownNow();
        }
    }

    @Test
    void aClientWithACertificateOfTheAuthorityReachesTheRpc() {
        String transferId = UUID.randomUUID().toString();

        ReserveFundsResponse response = reserve(
                presenting(orchestrator()), orchestrator(), transferId, newAccount("100.0000"), newAccount("0.0000"));

        assertThat(response.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
        assertThat(reservations.findByTransferId(transferId)).isPresent();
    }

    @ParameterizedTest(name = "{0}: the call is refused as unavailable and nothing is written")
    @EnumSource(Refused.class)
    void aClientWithoutAnAcceptedCertificateIsRefused(Refused client) {
        String transferId = UUID.randomUUID().toString();
        UUID from = newAccount("100.0000");
        UUID to = newAccount("0.0000");

        assertThatThrownBy(() -> reserve(credentialsOf(client), certificatesOf(client), transferId, from, to))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));

        assertThat(reservations.findByTransferId(transferId)).isEmpty();
    }
}
