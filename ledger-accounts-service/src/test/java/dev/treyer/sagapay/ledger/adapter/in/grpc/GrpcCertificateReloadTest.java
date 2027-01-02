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
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ForwardingClientCallListener;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.MetadataUtils;
import io.micrometer.core.instrument.MeterRegistry;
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
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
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
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The gRPC port serves the certificate that is in its files, without a restart, and keeps the
 * previous one while the certificate, the key and the authority do not all load. Health and the
 * expiry metric report the certificate in service.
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
        AUTHORITY_EMPTY,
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

    @Autowired
    private HealthEndpoint health;

    @Autowired
    private MeterRegistry meters;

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
        return issueCertificate(1);
    }

    /** A negative number of days makes a certificate that has already expired. */
    private static Path issueCertificate(int days) {
        return TestCertificates.issue(
                TestCertificates.shared(),
                issued.resolve(UUID.randomUUID().toString()),
                "ledger-accounts-service",
                "serverAuth",
                "DNS:ledger-accounts-service",
                days);
    }

    private Status certificateHealth() {
        return health.healthForPath("ssl").getStatus();
    }

    /** The serial number the expiry metric gives for the certificate of each bundle. */
    private Map<String, String> reportedCertificates() {
        return meters.get("ssl.chain.expiry").tag("source", "keystore").gauges().stream()
                .collect(Collectors.toMap(
                        gauge -> gauge.getId().getTag("bundle"),
                        gauge -> gauge.getId().getTag("certificate")));
    }

    /** The serial number the expiry metric gives for the authority of each bundle. */
    private Map<String, String> reportedAuthorities() {
        return meters.get("ssl.chain.expiry").tag("source", "truststore").gauges().stream()
                .collect(Collectors.toMap(
                        gauge -> gauge.getId().getTag("bundle"),
                        gauge -> gauge.getId().getTag("certificate")));
    }

    private static String authoritySerial(Path certificates) throws IOException, CertificateException {
        try (InputStream authority = Files.newInputStream(certificates.resolve("ca.crt"))) {
            X509Certificate certificate =
                    (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(authority);
            return certificate.getSerialNumber().toString(16);
        }
    }

    /** The port's bundle and the one of the files both report the certificate of {@code certificates}. */
    private static Map<String, String> bundlesReporting(Path certificates) {
        String serial = TestCertificates.read(certificates).getSerialNumber().toString(16);
        return Map.of("ledger-grpc", serial, "ledger-grpc-server", serial);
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
                // The handshake is refused while an expired certificate is still served.
                .ignoreExceptions()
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
        return reserve(channel, new AtomicReference<>());
    }

    /** Also records the local address of the connection that carried the call. */
    private ReserveFundsResponse.Status reserve(ManagedChannel channel, AtomicReference<SocketAddress> connection) {
        UUID from = accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", BigDecimal.TEN))
                .getId();
        UUID to = accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", BigDecimal.ZERO))
                .getId();
        Metadata headers = new Metadata();
        headers.put(
                Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                "Bearer " + TestTokens.serviceToken().build());
        return LedgerServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers), recordingAddress(connection))
                .withDeadlineAfter(10, TimeUnit.SECONDS)
                .reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(from.toString())
                        .setToAccountId(to.toString())
                        .setAmount(Money.newBuilder().setCurrency("EUR").setAmount("1.00"))
                        .build())
                .getStatus();
    }

    private static ClientInterceptor recordingAddress(AtomicReference<SocketAddress> connection) {
        return new ClientInterceptor() {
            @Override
            public <Q, R> ClientCall<Q, R> interceptCall(
                    MethodDescriptor<Q, R> method, CallOptions options, Channel next) {
                ClientCall<Q, R> call = next.newCall(method, options);
                return new ForwardingClientCall.SimpleForwardingClientCall<>(call) {
                    @Override
                    public void start(Listener<R> listener, Metadata headers) {
                        super.start(
                                new ForwardingClientCallListener.SimpleForwardingClientCallListener<>(listener) {
                                    @Override
                                    public void onHeaders(Metadata received) {
                                        connection.set(call.getAttributes().get(Grpc.TRANSPORT_ATTR_LOCAL_ADDR));
                                        super.onHeaders(received);
                                    }
                                },
                                headers);
                    }
                };
            }
        };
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
            // The certificate and the key are renewed and valid: the authority alone holds them back.
            case AUTHORITY_PARTLY_WRITTEN -> {
                write("ca.crt", firstHalf(renewed.resolve("ca.crt")));
                install(renewed, "tls.key", "tls.crt");
            }
            case AUTHORITY_EMPTY -> {
                write("ca.crt", new byte[0]);
                install(renewed, "tls.key", "tls.crt");
            }
            case KEY_OF_ANOTHER_CERTIFICATE -> install(renewed, "tls.key");
        }
    }

    @Test
    void newConnectionsAreServedTheRenewedCertificate() throws IOException {
        ManagedChannel opened = openChannel();
        try {
            AtomicReference<SocketAddress> before = new AtomicReference<>();
            assertThat(reserve(opened, before)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
            Path renewed = issueCertificate();

            install(renewed, "tls.key", "tls.crt");

            awaitServed(renewed);
            // The connection opened before the renewal is left alone.
            AtomicReference<SocketAddress> after = new AtomicReference<>();
            assertThat(reserve(opened, after)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
            assertThat(after.get()).isNotNull().isEqualTo(before.get());
            assertThat(certificateHealth()).isEqualTo(Status.UP);
            assertThat(reportedCertificates()).isEqualTo(bundlesReporting(renewed));
            ManagedChannel reopened = openChannel();
            try {
                assertThat(reserve(reopened)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
            } finally {
                reopened.shutdownNow();
            }
        } finally {
            opened.shutdownNow();
        }
    }

    @Test
    void anExpiredCertificateTurnsHealthRedUntilItsRenewalIsPublished() throws IOException {
        install(issueCertificate(-1), "tls.key", "tls.crt");
        Awaitility.await()
                .atMost(WAIT)
                .untilAsserted(() -> assertThat(certificateHealth()).isEqualTo(Status.OUT_OF_SERVICE));
        Path renewed = issueCertificate();

        install(renewed, "tls.key", "tls.crt");

        awaitServed(renewed);
        assertThat(certificateHealth()).isEqualTo(Status.UP);
        assertThat(reportedCertificates()).isEqualTo(bundlesReporting(renewed));
    }

    @Test
    void aRenewalWithAnotherAuthorityLeavesThePortTrustingTheOneReadAtStartup() throws Exception {
        Path another = issued.resolve(UUID.randomUUID().toString());
        TestCertificates.generate(another);
        Path replacement = another.resolve("ledger-accounts-service");
        Path renewed = issueCertificate();

        install(replacement, "ca.crt");
        install(renewed, "tls.key", "tls.crt");

        awaitServed(renewed);
        Map<String, String> authorities = Map.of(
                "ledger-grpc", authoritySerial(replacement),
                "ledger-grpc-server", authoritySerial(TestCertificates.shared().resolve("ledger-accounts-service")));
        Awaitility.await()
                .atMost(WAIT)
                .untilAsserted(() -> assertThat(reportedAuthorities()).isEqualTo(authorities));
        assertThat(reportedCertificates()).isEqualTo(bundlesReporting(renewed));
        ManagedChannel channel = openChannel();
        try {
            assertThat(reserve(channel)).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
        } finally {
            channel.shutdownNow();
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
        assertThat(certificateHealth()).isEqualTo(Status.UP);
        assertThat(reportedCertificates()).isEqualTo(bundlesReporting(previous));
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
        assertThat(reportedCertificates()).isEqualTo(bundlesReporting(renewed));
    }
}
