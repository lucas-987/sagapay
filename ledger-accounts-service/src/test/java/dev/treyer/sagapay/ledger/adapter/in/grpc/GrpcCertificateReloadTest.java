package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.MetadataUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The gRPC port serves the certificate that is in its files, without a restart, and keeps the
 * previous one while the files do not make a certificate and its key.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(properties = {"spring.grpc.server.port=0", "spring.ssl.bundle.watch.file.quiet-period=500ms"})
@Import(TestcontainersConfiguration.class)
class GrpcCertificateReloadTest {

    private static final KeySetServer IDENTITY_PROVIDER = new KeySetServer();
    private static final Duration WAIT = Duration.ofSeconds(30);

    @TempDir
    private static Path issued;

    /** The directory the ledger reads, as Compose mounts it. */
    private static Path mounted;

    /** What the files hold instead of a certificate and its key. */
    enum Invalid {
        CERTIFICATE_PARTLY_WRITTEN,
        KEY_PARTLY_WRITTEN,
        CERTIFICATE_EMPTY,
        AUTHORITY_PARTLY_WRITTEN,
        KEY_OF_ANOTHER_CERTIFICATE
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("LEDGER_CERTS_DIR", () -> mounted.toString());
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY_PROVIDER::url);
    }

    @BeforeAll
    static void mountCertificates() throws IOException {
        mounted = Files.createDirectory(issued.resolve("mounted"));
        for (String file : List.of("tls.crt", "tls.key", "ca.crt")) {
            Files.copy(
                    TestCertificates.shared().resolve("ledger-accounts-service").resolve(file), mounted.resolve(file));
        }
    }

    @AfterAll
    static void stopIdentityProvider() {
        IDENTITY_PROVIDER.stop();
    }

    @LocalGrpcServerPort
    private int port;

    @Autowired
    private AccountJpaRepository accounts;

    /** One context for every connection of a test, so that a session could be resumed. */
    private SSLContext client;

    private Path previous;

    @BeforeEach
    void serveAKnownCertificate() throws IOException {
        Path orchestrator = TestCertificates.shared().resolve("transfer-orchestrator");
        client = SslBundle.of(new PemSslStoreBundle(
                        PemSslStoreDetails.forCertificate("file:" + orchestrator.resolve("tls.crt"))
                                .withPrivateKey("file:" + orchestrator.resolve("tls.key")),
                        PemSslStoreDetails.forCertificate("file:" + orchestrator.resolve("ca.crt"))))
                .createSslContext();
        previous = issueCertificate();
        install(previous, "tls.key", "tls.crt", "ca.crt");
        awaitServed(previous);
    }

    private static Path issueCertificate() {
        return TestCertificates.issue(
                TestCertificates.shared(),
                issued.resolve(UUID.randomUUID().toString()),
                "ledger-accounts-service",
                "serverAuth",
                "DNS:ledger-accounts-service",
                1);
    }

    /** Each file is renamed into place, as the certificate script does it. */
    private static void install(Path certificates, String... files) throws IOException {
        for (String file : files) {
            write(file, Files.readAllBytes(certificates.resolve(file)));
        }
    }

    private static void write(String file, byte[] content) throws IOException {
        Path staged = Files.write(issued.resolve(file + ".staged"), content);
        Files.move(staged, mounted.resolve(file), StandardCopyOption.ATOMIC_MOVE);
    }

    private X509Certificate servedCertificate() {
        try (SSLSocket socket = (SSLSocket) client.getSocketFactory().createSocket("localhost", port)) {
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setApplicationProtocols(new String[] {"h2"});
            socket.setSSLParameters(parameters);
            socket.setSoTimeout(10_000);
            // The server speaks first: reading it also takes the session ticket, if any.
            socket.getInputStream().read();
            return (X509Certificate) socket.getSession().getPeerCertificates()[0];
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void awaitServed(Path certificates) {
        Awaitility.await()
                .atMost(WAIT)
                .untilAsserted(() -> assertThat(servedCertificate()).isEqualTo(TestCertificates.read(certificates)));
    }

    private ManagedChannel openChannel() throws IOException {
        Path orchestrator = TestCertificates.shared().resolve("transfer-orchestrator");
        return Grpc.newChannelBuilder(
                        "localhost:" + port,
                        TlsChannelCredentials.newBuilder()
                                .trustManager(orchestrator.resolve("ca.crt").toFile())
                                .keyManager(
                                        orchestrator.resolve("tls.crt").toFile(),
                                        orchestrator.resolve("tls.key").toFile())
                                .build())
                // The certificate of the ledger names its Compose service only.
                .overrideAuthority("ledger-accounts-service")
                .build();
    }

    private ReserveFundsResponse.Status reserve(ManagedChannel channel) {
        UUID from = accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", BigDecimal.TEN))
                .getId();
        UUID to = accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", BigDecimal.ZERO))
                .getId();
        Metadata headers = new Metadata();
        headers.put(
                Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                "Bearer " + TestTokens.serviceToken().build());
        return LedgerServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withDeadlineAfter(10, TimeUnit.SECONDS)
                .reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(from.toString())
                        .setToAccountId(to.toString())
                        .setAmount(Money.newBuilder().setCurrency("EUR").setAmount("1.00"))
                        .build())
                .getStatus();
    }

    private static List<String> keyLines(Path certificates) throws IOException {
        return Files.readAllLines(certificates.resolve("tls.key")).stream()
                .filter(line -> !line.startsWith("-----"))
                .toList();
    }

    private static List<Object> errorMessages(CapturedOutput output) {
        List<Object> messages = new ArrayList<>();
        output.getOut().lines().filter(line -> line.startsWith("{")).forEach(line -> {
            Map<?, ?> event = JsonMapper.shared().readValue(line, Map.class);
            // The thread that reloads the files: other errors are not about them.
            if ("ERROR".equals(event.get("level")) && "ssl-bundle-watcher".equals(event.get("thread_name"))) {
                messages.add(event.get("message"));
            }
        });
        return messages;
    }

    private static byte[] firstHalf(Path file) throws IOException {
        String content = Files.readString(file);
        return content.substring(0, content.length() / 2).getBytes();
    }

    private static void damage(Invalid invalid, Path renewed) throws IOException {
        switch (invalid) {
            case CERTIFICATE_PARTLY_WRITTEN -> write("tls.crt", firstHalf(renewed.resolve("tls.crt")));
            case KEY_PARTLY_WRITTEN -> write("tls.key", firstHalf(renewed.resolve("tls.key")));
            case CERTIFICATE_EMPTY -> write("tls.crt", new byte[0]);
            case AUTHORITY_PARTLY_WRITTEN -> write("ca.crt", firstHalf(renewed.resolve("ca.crt")));
            case KEY_OF_ANOTHER_CERTIFICATE -> install(renewed, "tls.key");
        }
    }

    @Test
    void newConnectionsAreServedTheRenewedCertificate() throws IOException {
        ManagedChannel opened = openChannel();
        try {
            assertThat(reserve(opened)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
            Path renewed = issueCertificate();

            install(renewed, "tls.key", "tls.crt");

            awaitServed(renewed);
            // The connection opened before the renewal is left alone.
            assertThat(reserve(opened)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
            ManagedChannel after = openChannel();
            try {
                assertThat(reserve(after)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
            } finally {
                after.shutdownNow();
            }
        } finally {
            opened.shutdownNow();
        }
    }

    @ParameterizedTest(name = "{0}: the previous certificate is served and the error is logged without the key")
    @EnumSource(Invalid.class)
    void anInvalidFileLeavesThePreviousCertificateInService(Invalid invalid, CapturedOutput output) throws IOException {
        Path renewed = issueCertificate();

        damage(invalid, renewed);

        Awaitility.await()
                .atMost(WAIT)
                .untilAsserted(() -> assertThat(errorMessages(output)).containsOnly("Unexpected SSL reload error"));
        assertThat(servedCertificate()).isEqualTo(TestCertificates.read(previous));
        ManagedChannel channel = openChannel();
        try {
            assertThat(reserve(channel)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
        } finally {
            channel.shutdownNow();
        }
        for (Path certificates : List.of(previous, renewed)) {
            assertThat(keyLines(certificates))
                    .isNotEmpty()
                    .allSatisfy(line -> assertThat(output).doesNotContain(line.substring(0, 24)));
        }

        install(renewed, "tls.key", "tls.crt", "ca.crt");

        awaitServed(renewed);
    }
}
