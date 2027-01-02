package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import com.google.protobuf.Timestamp;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.TlsServerCredentials;
import io.grpc.stub.StreamObserver;
import io.micrometer.core.instrument.MeterRegistry;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The orchestrator uses the certificate that is in its files, without a restart, and keeps the
 * previous one while the certificate, the key and the authority do not all load, which health and the
 * expiry metric report too. The identity provider and the
 * ledger are fakes over mutual TLS: the first names in each token the certificate that obtained
 * it, the second records it with the certificate of the connection.
 */
@ExtendWith(OutputCaptureExtension.class)
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
        properties = {
            "spring.ssl.bundle.watch.file.quiet-period=500ms",
            "saga.expiry.interval-ms=3600000",
            "saga.resumption.interval-ms=3600000",
            "ledger.grpc.deadline-ms=5000"
        })
class LedgerCertificateReloadTest {

    private static final Duration WAIT = Duration.ofSeconds(60);
    private static final int LEDGER_PORT = freePort();
    private static final List<Call> CALLS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger TOKENS = new AtomicInteger();

    @TempDir
    private static Path issued;

    /** The directory the orchestrator reads, as Compose mounts it. */
    private static Path mounted;

    private static HttpsServer identityProvider;
    private Server ledger;

    /** What one call to the ledger showed: the certificate of its connection and its token. */
    private record Call(String certificate, String token) {}

    /** What the files hold instead of a certificate and its key. */
    enum Invalid {
        CERTIFICATE_PARTLY_WRITTEN,
        KEY_PARTLY_WRITTEN,
        CERTIFICATE_EMPTY,
        AUTHORITY_PARTLY_WRITTEN,
        AUTHORITY_EMPTY,
        KEY_OF_ANOTHER_CERTIFICATE
    }

    @Autowired
    private LedgerFundsPort funds;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    private HealthEndpoint health;

    @Autowired
    private MeterRegistry meters;

    private Path previous;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("ORCHESTRATOR_CERTS_DIR", () -> mounted.toString());
        registry.add(
                "ledger.auth.token-uri",
                () -> "https://localhost:" + identityProvider.getAddress().getPort() + "/token");
        registry.add("spring.grpc.client.channel.ledger.target", () -> "static://localhost:" + LEDGER_PORT);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @BeforeAll
    static void startIdentityProvider() throws Exception {
        mounted = Files.createDirectory(issued.resolve("mounted"));
        for (String file : List.of("tls.crt", "tls.key", "ca.crt")) {
            Files.copy(
                    TestCertificates.shared().resolve("transfer-orchestrator").resolve(file), mounted.resolve(file));
        }
        Path certificate = serverCertificate("identity-provider");
        SslBundle bundle = SslBundle.of(new PemSslStoreBundle(
                PemSslStoreDetails.forCertificate("file:" + certificate.resolve("tls.crt"))
                        .withPrivateKey("file:" + certificate.resolve("tls.key")),
                PemSslStoreDetails.forCertificate("file:" + certificate.resolve("ca.crt"))));
        identityProvider = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        identityProvider.setHttpsConfigurator(new HttpsConfigurator(bundle.createSslContext()) {
            @Override
            public void configure(HttpsParameters parameters) {
                var ssl = getSSLContext().getDefaultSSLParameters();
                ssl.setNeedClientAuth(true);
                parameters.setSSLParameters(ssl);
            }
        });
        identityProvider.createContext("/token", exchange -> {
            SSLSession session = ((HttpsExchange) exchange).getSSLSession();
            byte[] answer = "{\"access_token\":\"%s:%d\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                    .formatted(peerThumbprint(session), TOKENS.incrementAndGet())
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(answer);
            }
        });
        identityProvider.start();
    }

    @AfterAll
    static void stopIdentityProvider() {
        identityProvider.stop(0);
    }

    private static Path serverCertificate(String directory) {
        return TestCertificates.issue(
                TestCertificates.shared(),
                issued.resolve(directory),
                "ledger-accounts-service",
                "serverAuth",
                "DNS:localhost,IP:127.0.0.1");
    }

    private void startLedger() throws IOException {
        Path certificate = serverCertificate("ledger-" + UUID.randomUUID());
        Context.Key<String> peer = Context.key("peer");
        Context.Key<String> authorization = Context.key("authorization");
        ServerInterceptor recording = new ServerInterceptor() {
            @Override
            public <Q, R> ServerCall.Listener<Q> interceptCall(
                    ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
                String token = headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER));
                Context context = Context.current()
                        .withValue(peer, peerThumbprint(call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION)))
                        .withValue(authorization, token);
                return Contexts.interceptCall(context, call, headers, next);
            }
        };
        ledger = Grpc.newServerBuilderForPort(
                        LEDGER_PORT,
                        TlsServerCredentials.newBuilder()
                                .keyManager(
                                        certificate.resolve("tls.crt").toFile(),
                                        certificate.resolve("tls.key").toFile())
                                .trustManager(certificate.resolve("ca.crt").toFile())
                                .clientAuth(TlsServerCredentials.ClientAuth.REQUIRE)
                                .build())
                .intercept(recording)
                .addService(new LedgerServiceGrpc.LedgerServiceImplBase() {
                    @Override
                    public void reserveFunds(
                            ReserveFundsRequest request, StreamObserver<ReserveFundsResponse> responseObserver) {
                        CALLS.add(new Call(peer.get(), authorization.get().substring("Bearer ".length())));
                        responseObserver.onNext(ReserveFundsResponse.newBuilder()
                                .setStatus(ReserveFundsResponse.Status.STATUS_OK)
                                .setReservationId(UUID.randomUUID().toString())
                                .setExpiresAt(Timestamp.newBuilder()
                                        .setSeconds(Instant.now().getEpochSecond() + 300))
                                .build());
                        responseObserver.onCompleted();
                    }
                })
                .build()
                .start();
    }

    private void restartLedger() throws Exception {
        ledger.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
        startLedger();
    }

    private static String peerThumbprint(SSLSession session) {
        try {
            return thumbprint(session.getPeerCertificates()[0]);
        } catch (SSLPeerUnverifiedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String thumbprint(Certificate certificate) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        } catch (NoSuchAlgorithmException | CertificateEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String thumbprintOf(Path certificates) throws Exception {
        try (var content = Files.newInputStream(certificates.resolve("tls.crt"))) {
            return thumbprint(CertificateFactory.getInstance("X.509").generateCertificate(content));
        }
    }

    private static Path issueCertificate() {
        return TestCertificates.issue(
                TestCertificates.shared(),
                issued.resolve(UUID.randomUUID().toString()),
                "transfer-orchestrator",
                "clientAuth",
                "DNS:transfer-orchestrator");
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

    private Status certificateHealth() {
        return health.healthForPath("ssl").getStatus();
    }

    /** The serial numbers the expiry metric gives for the orchestrator's own certificate. */
    private List<String> reportedCertificates() {
        return meters.get("ssl.chain.expiry").tag("bundle", "ledger-auth").tag("source", "keystore").gauges().stream()
                .map(gauge -> gauge.getId().getTag("certificate"))
                .toList();
    }

    private static String serialOf(Path certificates) throws Exception {
        try (var content = Files.newInputStream(certificates.resolve("tls.crt"))) {
            var certificate = CertificateFactory.getInstance("X.509").generateCertificate(content);
            return ((X509Certificate) certificate).getSerialNumber().toString(16);
        }
    }

    private Call reserve() {
        funds.reserveFunds(
                UUID.randomUUID().toString(), UUID.randomUUID(), UUID.randomUUID(), Money.newInstance("1.00", "EUR"));
        return CALLS.getLast();
    }

    private void awaitCallsWith(Path certificates) throws Exception {
        String expected = thumbprintOf(certificates);
        // The new ledger of each test is reached once the channel has waited out its backoff.
        Awaitility.await().atMost(WAIT).ignoreExceptions().untilAsserted(() -> {
            breakers.circuitBreaker("ledger").reset();
            assertThat(reserve().certificate()).isEqualTo(expected);
        });
    }

    @BeforeEach
    void useAKnownCertificate() throws Exception {
        startLedger();
        previous = issueCertificate();
        install(previous, "tls.key", "tls.crt", "ca.crt");
        awaitCallsWith(previous);
        CALLS.clear();
    }

    @AfterEach
    void stopLedger() throws Exception {
        ledger.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
    }

    @Test
    void aRenewedCertificateReplacesTheTokenAndTheConnectionWithoutFailingACall() throws Exception {
        Call before = reserve();
        Path renewed = issueCertificate();
        String renewedThumbprint = thumbprintOf(renewed);
        AtomicBoolean done = new AtomicBoolean();
        try (ExecutorService callers = Executors.newFixedThreadPool(4)) {
            List<Future<?>> calls = new ArrayList<>();
            for (int caller = 0; caller < 4; caller++) {
                calls.add(callers.submit(() -> {
                    while (!done.get()) {
                        reserve();
                    }
                }));
            }
            try {
                install(renewed, "tls.key", "tls.crt");
                Awaitility.await()
                        .atMost(WAIT)
                        .until(() -> CALLS.stream()
                                .anyMatch(call -> call.certificate().equals(renewedThumbprint)));
            } finally {
                done.set(true);
            }
            for (Future<?> call : calls) {
                call.get();
            }
        }

        assertThat(before.certificate()).isEqualTo(thumbprintOf(previous));
        assertThat(reserve().certificate()).isEqualTo(renewedThumbprint);
        assertThat(certificateHealth()).isEqualTo(Status.UP);
        assertThat(reportedCertificates()).containsExactly(serialOf(renewed));
        // Every call, whenever it was made, carried a token obtained with its own certificate.
        assertThat(CALLS).allSatisfy(call -> assertThat(call.token()).startsWith(call.certificate() + ":"));
    }

    private static byte[] firstHalf(Path file) throws IOException {
        String content = Files.readString(file);
        return content.substring(0, content.length() / 2).getBytes(StandardCharsets.UTF_8);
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

    @ParameterizedTest(name = "{0}: the previous certificate stays in use and the error is logged without the key")
    @EnumSource(Invalid.class)
    void anInvalidFileLeavesThePreviousCertificateInUse(Invalid invalid, CapturedOutput output) throws Exception {
        Call before = reserve();
        Path renewed = issueCertificate();

        damage(invalid, renewed);

        Awaitility.await()
                .atMost(WAIT)
                .untilAsserted(() -> assertThat(errorMessages(output)).containsOnly("Unexpected SSL reload error"));
        // The same connection and the same token.
        assertThat(reserve()).isEqualTo(before);
        assertThat(certificateHealth()).isEqualTo(Status.UP);
        assertThat(reportedCertificates()).containsExactly(serialOf(previous));
        // A connection opened now shows the previous certificate too.
        restartLedger();
        Awaitility.await().atMost(WAIT).ignoreExceptions().untilAsserted(() -> {
            breakers.circuitBreaker("ledger").reset();
            assertThat(reserve()).isEqualTo(before);
        });
        for (Path certificates : List.of(previous, renewed)) {
            assertThat(keyLines(certificates))
                    .isNotEmpty()
                    .allSatisfy(line -> assertThat(output).doesNotContain(line.substring(0, 24)));
        }

        install(renewed, "tls.key", "tls.crt", "ca.crt");

        awaitCallsWith(renewed);
    }
}
