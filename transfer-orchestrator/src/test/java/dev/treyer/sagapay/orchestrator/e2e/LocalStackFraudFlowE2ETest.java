package dev.treyer.sagapay.orchestrator.e2e;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.orchestrator.adapter.in.rest.ActivityStreamSupport;
import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.MetadataUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.ComposeContainer;
import org.testcontainers.containers.ContainerState;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The stack exactly as {@code infra/docker-compose.yml} runs it, driven over HTTP the way the
 * README does. Only the secrets and the confirmation window are given through the environment.
 *
 * <p>The compose file publishes fixed host ports (8081 to 8083, 8180, 5432 to 5434, 6379, 29092) and
 * the build takes minutes: the ports must be free, and the class must not run in parallel with
 * another stack or build.
 */
class LocalStackFraudFlowE2ETest {

    private static final String VERIFICATION_CODE = "compose-verification-code";
    private static final Duration WAIT = Duration.ofSeconds(60);
    private static final int GATEWAY_PORT = 8080;
    // Published on 8080 by default; the test takes any free host port, which a developer machine
    // may already use for something else. The gateway listens on 8080 inside the network either way.
    private static final int GATEWAY_HOST_PORT = freePort();
    private static final int LEDGER_PORT = 8081;
    private static final int ORCHESTRATOR_PORT = 8082;
    private static final int FRAUD_PORT = 8083;
    private static final int KEYCLOAK_PORT = 8180;
    // Neither is published by the stack: the test reaches them as a program inside its network would.
    private static final int LEDGER_GRPC_PORT = 9091;
    private static final int KEYCLOAK_TLS_PORT = 8443;
    private static final String PKCE_CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    private static final String ISSUER = "http://localhost:8180/realms/sagapay";

    @TempDir
    private static Path certificates;

    private static ComposeContainer stack;
    private static RestClient gateway;
    private static RestClient ledger;
    private static RestClient orchestrator;
    private static RestClient keycloak;

    @BeforeAll
    static void startStack() {
        File compose = Paths.get(System.getProperty("user.dir"))
                .getParent()
                .resolve("infra/docker-compose.yml")
                .toFile();
        E2ESupport.generateCertificates(certificates);
        stack = new ComposeContainer(compose)
                .withBuild(true)
                .withEnv(Map.ofEntries(
                        Map.entry("MAVEN_MIRROR_URL", System.getenv().getOrDefault("MAVEN_MIRROR_URL", "")),
                        Map.entry("LEDGER_DB_PASSWORD", "compose-db-password"),
                        Map.entry("ORCHESTRATOR_DB_PASSWORD", "compose-db-password"),
                        Map.entry("FRAUD_DB_PASSWORD", "compose-db-password"),
                        Map.entry("APICURIO_DB_PASSWORD", "compose-db-password"),
                        Map.entry("LEDGER_APP_PASSWORD", "compose-ledger-password"),
                        Map.entry("ORCHESTRATOR_APP_PASSWORD", "compose-orchestrator-password"),
                        Map.entry("FRAUD_APP_PASSWORD", "compose-fraud-password"),
                        Map.entry("FRAUD_CONNECTOR_PASSWORD", "compose-connector-password"),
                        Map.entry("ORCHESTRATOR_CONNECTOR_PASSWORD", "compose-connector-password"),
                        Map.entry("KEYCLOAK_ADMIN_PASSWORD", "compose-keycloak-password"),
                        Map.entry("KEYCLOAK_ENV_FILE", sampleUserPasswords().toString()),
                        Map.entry("SAGAPAY_CERTS_DIR", certificates.toString()),
                        Map.entry("ORCHESTRATOR_CLIENT_ID", "transfer-orchestrator"),
                        Map.entry("SCRAPER_PASSWORD", SCRAPER_PASSWORD),
                        Map.entry("SAGAPAY_FRAUD_VERIFICATION_CODE", VERIFICATION_CODE),
                        Map.entry("SAGA_CONFIRMATION_WINDOW_MS", "10000"),
                        Map.entry("GATEWAY_HOST_PORT", String.valueOf(GATEWAY_HOST_PORT))))
                .withExposedService(
                        "api-gateway", GATEWAY_PORT, Wait.forHealthcheck().withStartupTimeout(Duration.ofMinutes(10)))
                .withExposedService(
                        "ledger-accounts-service",
                        LEDGER_PORT,
                        Wait.forHealthcheck().withStartupTimeout(Duration.ofMinutes(10)))
                .withExposedService(
                        "ledger-accounts-service",
                        LEDGER_GRPC_PORT,
                        Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(10)))
                .withExposedService(
                        "transfer-orchestrator",
                        ORCHESTRATOR_PORT,
                        Wait.forHealthcheck().withStartupTimeout(Duration.ofMinutes(10)))
                .withExposedService(
                        "fraud-detection-service",
                        FRAUD_PORT,
                        Wait.forHealthcheck().withStartupTimeout(Duration.ofMinutes(10)))
                .withExposedService(
                        "keycloak",
                        KEYCLOAK_PORT,
                        Wait.forHttp("/realms/sagapay").withStartupTimeout(Duration.ofMinutes(10)))
                .withExposedService(
                        "keycloak",
                        KEYCLOAK_TLS_PORT,
                        Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(10)));
        stack.start();
        gateway = clientOf("api-gateway", GATEWAY_PORT);
        ledger = clientOf("ledger-accounts-service", LEDGER_PORT);
        orchestrator = clientOf("transfer-orchestrator", ORCHESTRATOR_PORT);
        keycloak = clientOf("keycloak", KEYCLOAK_PORT);
    }

    /** Each sample user's password is their handle, in the file format Compose reads. */
    private static Path sampleUserPasswords() {
        try {
            Path file = Files.createTempFile("keycloak", ".env");
            file.toFile().deleteOnExit();
            // Keycloak's container mounts the file with these permissions and runs as a user of its own.
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
            return Files.writeString(
                    file,
                    "MARCO_PASSWORD=marco\nINES_PASSWORD=ines\nHUGO_PASSWORD=hugo\nJULIEN_PASSWORD=julien\nGINA_PASSWORD=gina\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stopStack() {
        if (stack != null) {
            stack.stop();
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String baseUrlOf(String service, int port) {
        return "http://" + stack.getServiceHost(service, port) + ":" + stack.getServicePort(service, port);
    }

    private static RestClient clientOf(String service, int port) {
        return RestClient.create(baseUrlOf(service, port));
    }

    private static UUID flaggedTransfer(String token, UUID recipientId) {
        return send(orchestrator, token, recipientId, "500.00");
    }

    private static UUID send(RestClient through, String token, UUID recipientId, String amount) {
        Map<?, ?> created = through.post()
                .uri("/v1/transfers")
                .headers(headers -> headers.setBearerAuth(token))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"toUserId": "%s", "amount": {"currency": "EUR", "amount": "%s"}}""".formatted(recipientId, amount))
                .retrieve()
                .body(Map.class);
        return UUID.fromString((String) created.get("id"));
    }

    private static int confirm(UUID transferId, String token) {
        return confirm(orchestrator, transferId, token, VERIFICATION_CODE);
    }

    private static int confirm(RestClient through, UUID transferId, String token, String code) {
        return through.post()
                .uri("/v1/transfers/{id}:confirm", transferId)
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"verificationToken\": \"%s\"}".formatted(code))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value();
    }

    /** Management port of each service, never published: only the network of the stack reaches it. */
    private static final Map<String, Integer> MANAGEMENT_PORTS = Map.of(
            "api-gateway", 9080,
            "ledger-accounts-service", 9081,
            "transfer-orchestrator", 9082,
            "fraud-detection-service", 9083);

    private static final String SCRAPER_PASSWORD = "compose-scraper-password";
    private static final String SCRAPER_BASIC =
            "Basic " + Base64.getEncoder().encodeToString(("scraper:" + SCRAPER_PASSWORD).getBytes());

    @Test
    @DisplayName("Every service of the stack is healthy")
    void everyServiceIsHealthy() {
        assertThat(MANAGEMENT_PORTS.keySet())
                .allSatisfy(service -> assertThat(stack.getContainerByServiceName(service))
                        .hasValueSatisfying(
                                container -> assertThat(container.isHealthy()).isTrue()));
    }

    @ParameterizedTest(name = "{0} reports UP on its management port, with no credential")
    @CsvSource({
        "api-gateway,9080",
        "ledger-accounts-service,9081",
        "transfer-orchestrator,9082",
        "fraud-detection-service,9083"
    })
    void everyServiceReportsUpOnItsManagementPort(String service, int port) throws Exception {
        assertThat(statusInNetwork(service, port, "/actuator/health", null)).isEqualTo(200);
        assertThat(bodyInNetwork(service, port, "/actuator/health"))
                .isEqualTo("{\"groups\":[\"liveness\",\"readiness\"],\"status\":\"UP\"}");
    }

    @Test
    @DisplayName("No management port answers from the host")
    void noManagementPortAnswersFromTheHost() {
        assertThat(MANAGEMENT_PORTS.values())
                .allSatisfy(port -> assertThatThrownBy(() -> {
                            try (Socket socket = new Socket()) {
                                socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
                            }
                        })
                        .isInstanceOf(ConnectException.class));
    }

    @ParameterizedTest(name = "{0} answers 401 with no credential, 401 to a user token and 200 to the scraper")
    @CsvSource({
        "api-gateway,9080",
        "ledger-accounts-service,9081",
        "transfer-orchestrator,9082",
        "fraud-detection-service,9083"
    })
    void metricsAreBehindTheScraperCredential(String service, int port) throws Exception {
        String userToken = "Bearer " + tokenFor("marco");

        assertThat(statusInNetwork(service, port, "/actuator/prometheus", null)).isEqualTo(401);
        assertThat(statusInNetwork(service, port, "/actuator/prometheus", userToken))
                .isEqualTo(401);
        assertThat(statusInNetwork(service, port, "/actuator/prometheus", SCRAPER_BASIC))
                .isEqualTo(200);
    }

    /** Calls a management port from another container of the network, over that container's wget. */
    private static int statusInNetwork(String service, int port, String path, String authorization) throws Exception {
        String header = authorization == null ? "" : "--header 'Authorization: " + authorization + "' ";
        // -S prints the status line on stderr; wget exits non-zero on a 4xx, which the pipe hides.
        String output = callerOf(service)
                .execInContainer(
                        "sh",
                        "-c",
                        "wget -q -S -O /dev/null " + header + urlOf(service, port, path) + " 2>&1 | head -1")
                .getStdout();
        Matcher line = Pattern.compile("HTTP/1\\.[01] (\\d{3})").matcher(output);
        assertThat(line.find()).as("a status line in '%s'", output).isTrue();
        return Integer.parseInt(line.group(1));
    }

    private static String bodyInNetwork(String service, int port, String path) throws Exception {
        return callerOf(service)
                .execInContainer("wget", "-q", "-O", "-", urlOf(service, port, path))
                .getStdout();
    }

    private static ContainerState callerOf(String service) {
        return stack.getContainerByServiceName(service.equals("api-gateway") ? "transfer-orchestrator" : "api-gateway")
                .orElseThrow();
    }

    private static String urlOf(String service, int port, String path) {
        return "http://" + service + ":" + port + path;
    }

    private static String tokenFor(String handle) {
        Map<?, ?> token = keycloak.post()
                .uri("/realms/sagapay/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body("grant_type=password&client_id=sagapay-cli&username=%s&password=%s".formatted(handle, handle))
                .retrieve()
                .body(Map.class);
        return (String) token.get("access_token");
    }

    /**
     * The token the orchestrator calls the ledger with, as it obtains it: over TLS, with its
     * certificate. The connection is made to the mapped port, but Keycloak's certificate is checked
     * for the name it has inside the network.
     */
    private static String orchestratorToken() throws Exception {
        String form = "grant_type=client_credentials&client_id=transfer-orchestrator";
        String request = "POST /realms/sagapay/protocol/openid-connect/token HTTP/1.0\r\n"
                + "Host: keycloak:" + KEYCLOAK_TLS_PORT + "\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\n"
                + "Content-Length: " + form.length() + "\r\n\r\n"
                + form;
        String directory = "file:" + certificates.resolve("transfer-orchestrator") + "/";
        SSLContext context = SslBundle.of(new PemSslStoreBundle(
                        PemSslStoreDetails.forCertificate(directory + "tls.crt").withPrivateKey(directory + "tls.key"),
                        PemSslStoreDetails.forCertificate(directory + "ca.crt")))
                .createSslContext();
        try (Socket plain = new Socket(
                        stack.getServiceHost("keycloak", KEYCLOAK_TLS_PORT),
                        stack.getServicePort("keycloak", KEYCLOAK_TLS_PORT));
                SSLSocket tls = (SSLSocket)
                        context.getSocketFactory().createSocket(plain, "keycloak", KEYCLOAK_TLS_PORT, true)) {
            SSLParameters parameters = tls.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(parameters);
            tls.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String answer = new String(tls.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Map<?, ?> body =
                    JsonMapper.builder().build().readValue(answer.substring(answer.indexOf("\r\n\r\n") + 4), Map.class);
            return (String) body.get("access_token");
        }
    }

    private static ManagedChannel ledgerGrpcChannel(Path clientCertificate) throws IOException {
        return Grpc.newChannelBuilder(
                        stack.getServiceHost("ledger-accounts-service", LEDGER_GRPC_PORT) + ":"
                                + stack.getServicePort("ledger-accounts-service", LEDGER_GRPC_PORT),
                        TlsChannelCredentials.newBuilder()
                                .trustManager(
                                        clientCertificate.resolve("ca.crt").toFile())
                                .keyManager(
                                        clientCertificate.resolve("tls.crt").toFile(),
                                        clientCertificate.resolve("tls.key").toFile())
                                .build())
                .overrideAuthority("ledger-accounts-service")
                .build();
    }

    private static LedgerServiceGrpc.LedgerServiceBlockingStub ledgerGrpc(ManagedChannel channel, String token) {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        return LedgerServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withDeadlineAfter(30, TimeUnit.SECONDS);
    }

    private static Map<?, ?> claimsOf(String jwt) {
        byte[] payload = Base64.getUrlDecoder().decode(jwt.split("\\.")[1]);
        return JsonMapper.builder().build().readValue(payload, Map.class);
    }

    @Test
    @DisplayName("A token stolen from the orchestrator is refused with another certificate of the authority")
    void aTokenStolenFromTheOrchestratorIsRefusedWithAnotherCertificate() throws Exception {
        String stolenToken = orchestratorToken();
        Path thief = TestCertificates.issue(
                certificates,
                certificates.resolve("thief"),
                "transfer-orchestrator",
                "clientAuth",
                "DNS:transfer-orchestrator");
        String victimToken = tokenFor("julien");
        UUID victim = E2ESupport.lookupAccountId(ledger, "julien", victimToken);
        UUID accomplice = E2ESupport.lookupAccountId(ledger, "gina", victimToken);
        Map<?, ?> walletBefore = walletOf(victimToken);
        ManagedChannel orchestratorChannel = ledgerGrpcChannel(certificates.resolve("transfer-orchestrator"));
        ManagedChannel thiefChannel = ledgerGrpcChannel(thief);
        try {
            // The token itself is good: with the certificate it is bound to, the ledger answers.
            assertThat(ledgerGrpc(orchestratorChannel, stolenToken)
                            .getBalance(GetBalanceRequest.newBuilder()
                                    .setAccountId(victim.toString())
                                    .build())
                            .getBalance()
                            .getCurrency())
                    .isEqualTo("EUR");

            assertThatThrownBy(() -> ledgerGrpc(thiefChannel, stolenToken)
                            .reserveFunds(ReserveFundsRequest.newBuilder()
                                    .setTransferId(UUID.randomUUID().toString())
                                    .setFromAccountId(victim.toString())
                                    .setToAccountId(accomplice.toString())
                                    .setAmount(Money.newBuilder()
                                            .setCurrency("EUR")
                                            .setAmount("40.00")
                                            .build())
                                    .build()))
                    .isInstanceOfSatisfying(
                            StatusRuntimeException.class,
                            e -> assertThat(e.getStatus())
                                    .extracting(Status::getCode, Status::getDescription)
                                    .containsExactly(Status.Code.UNAUTHENTICATED, "Authentication failed"));

            assertThat(walletOf(victimToken)).isEqualTo(walletBefore);
        } finally {
            orchestratorChannel.shutdownNow();
            thiefChannel.shutdownNow();
        }
    }

    /** Read over a new connection, as a client of the ledger's gRPC port would. */
    private static X509Certificate certificateServedByTheLedger() throws Exception {
        String directory = "file:" + certificates.resolve("transfer-orchestrator") + "/";
        SSLContext context = SslBundle.of(new PemSslStoreBundle(
                        PemSslStoreDetails.forCertificate(directory + "tls.crt").withPrivateKey(directory + "tls.key"),
                        PemSslStoreDetails.forCertificate(directory + "ca.crt")))
                .createSslContext();
        try (SSLSocket tls = (SSLSocket) context.getSocketFactory()
                .createSocket(
                        stack.getServiceHost("ledger-accounts-service", LEDGER_GRPC_PORT),
                        stack.getServicePort("ledger-accounts-service", LEDGER_GRPC_PORT))) {
            SSLParameters parameters = tls.getSSLParameters();
            parameters.setApplicationProtocols(new String[] {"h2"});
            tls.setSSLParameters(parameters);
            tls.getInputStream().read();
            return (X509Certificate) tls.getSession().getPeerCertificates()[0];
        }
    }

    private static X509Certificate certificateIn(String service) throws Exception {
        try (InputStream file =
                Files.newInputStream(certificates.resolve(service).resolve("tls.crt"))) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(file);
        }
    }

    /** The addresses the ledger sees its gRPC connections come from. */
    private static Set<String> connectionsToTheLedger() throws Exception {
        String sockets = stack.getContainerByServiceName("ledger-accounts-service")
                .orElseThrow()
                .execInContainer("netstat", "-tn")
                .getStdout();
        return sockets.lines()
                .map(line -> line.trim().split("\\s+"))
                .filter(fields -> fields.length > 5
                        && fields[3].endsWith(":" + LEDGER_GRPC_PORT)
                        && fields[5].equals("ESTABLISHED"))
                .map(fields -> fields[4])
                .collect(Collectors.toSet());
    }

    private static String startOf(String service) {
        return stack.getContainerByServiceName(service)
                .orElseThrow()
                .getCurrentContainerInfo()
                .getState()
                .getStartedAt();
    }

    @Test
    @DisplayName("Transfers sent while the certificates are renewed are all settled, without a restart")
    void transfersSentDuringARenewalAreAllSettled() throws Exception {
        String senderToken = tokenFor("julien");
        UUID recipientId = E2ESupport.lookupAccountId(ledger, "gina", senderToken);
        // The recipient is then known, so that the series below is not held back by fraud screening.
        UUID first = send(orchestrator, senderToken, recipientId, "0.01");
        E2ESupport.waitForStatus(orchestrator, first, "Bearer " + senderToken, "POSTED", WAIT);
        List<String> services = List.of("ledger-accounts-service", "transfer-orchestrator");
        List<String> startsBefore =
                services.stream().map(LocalStackFraudFlowE2ETest::startOf).toList();
        X509Certificate ledgerBefore = certificateServedByTheLedger();
        Set<String> connectionsBefore = connectionsToTheLedger();
        assertThat(connectionsBefore).isNotEmpty();
        for (String service : services) {
            Files.delete(certificates.resolve(service).resolve("tls.crt"));
            Files.delete(certificates.resolve(service).resolve("tls.key"));
        }

        // The script of the README renews what is missing, under the same authority.
        E2ESupport.generateCertificates(certificates);
        List<UUID> sent = new ArrayList<>();
        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
            sent.add(send(orchestrator, senderToken, recipientId, "0.01"));
            assertThat(certificateServedByTheLedger()).isEqualTo(certificateIn("ledger-accounts-service"));
            // The orchestrator has opened a new connection, with its own new certificate.
            assertThat(connectionsToTheLedger()).isNotEmpty().doesNotContainAnyElementsOf(connectionsBefore);
        });
        sent.add(send(orchestrator, senderToken, recipientId, "0.01"));

        for (UUID transferId : sent) {
            E2ESupport.waitForStatus(orchestrator, transferId, "Bearer " + senderToken, "POSTED", WAIT);
        }
        assertThat(certificateServedByTheLedger()).isNotEqualTo(ledgerBefore);
        assertThat(services.stream().map(LocalStackFraudFlowE2ETest::startOf).toList())
                .isEqualTo(startsBefore);
    }

    private static Map<?, ?> walletOf(String token) {
        return ledger.get()
                .uri("/v1/wallet")
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(Map.class);
    }

    @Test
    @DisplayName("A token fetched for marco has the id of marco's account as subject")
    void tokenFetchedForMarcoHasTheIdOfMarcosAccountAsSubject() {
        UUID marcoAccountId = E2ESupport.lookupAccountId(ledger, "marco", tokenFor("marco"));

        Map<?, ?> claims = claimsOf(tokenFor("marco"));

        assertThat(claims.get("sub")).isEqualTo(marcoAccountId.toString());
    }

    @Test
    @DisplayName("The issuer is the public issuer from the host and from inside the network")
    void issuerIsThePublicIssuerFromTheHostAndFromInsideTheNetwork() throws Exception {
        String fromHost = (String) keycloak.get()
                .uri("/realms/sagapay/.well-known/openid-configuration")
                .retrieve()
                .body(Map.class)
                .get("issuer");
        // Keycloak's image has no curl: bash opens the connection, by the Compose name.
        String insideAnswer = stack.getContainerByServiceName("keycloak")
                .orElseThrow()
                .execInContainer(
                        "bash",
                        "-c",
                        "exec 3<>/dev/tcp/keycloak/8180;"
                                + " printf 'GET /realms/sagapay/.well-known/openid-configuration HTTP/1.0\\r\\nHost: keycloak:8180\\r\\n\\r\\n' >&3;"
                                + " cat <&3")
                .getStdout();
        String fromInside = insideAnswer.replaceAll("(?s).*\"issuer\":\"([^\"]*)\".*", "$1");

        assertThat(fromHost).isEqualTo(ISSUER);
        assertThat(fromInside).isEqualTo(ISSUER);
        assertThat(claimsOf(tokenFor("marco")).get("iss")).isEqualTo(ISSUER);
    }

    @ParameterizedTest
    @CsvSource({"julien, 00000000-0000-4000-a000-000000000010", "gina, 00000000-0000-4000-a000-000000000007"})
    @DisplayName("A sample user's token has its seeded account's id as subject and reads that wallet")
    void sampleUserTokenHasItsSeededAccountsIdAsSubjectAndReadsThatWallet(String handle, String accountId) {
        String token = tokenFor(handle);

        Map<?, ?> wallet = gateway.get()
                .uri("/v1/wallet")
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(Map.class);

        assertThat(claimsOf(token).get("sub")).isEqualTo(accountId);
        assertThat(claimsOf(token).get("iss")).isEqualTo(ISSUER);
        assertThat(wallet.get("accountId")).isEqualTo(accountId);
    }

    @Test
    @DisplayName("A token fetched from inside the network carries the public issuer and the ledger accepts it")
    void tokenFetchedFromInsideTheNetworkCarriesThePublicIssuerAndTheLedgerAcceptsIt() throws Exception {
        String answer = stack.getContainerByServiceName("keycloak")
                .orElseThrow()
                .execInContainer(
                        "bash",
                        "-c",
                        "body='grant_type=password&client_id=sagapay-cli&username=julien&password=julien';"
                                + " exec 3<>/dev/tcp/keycloak/8180;"
                                + " printf 'POST /realms/sagapay/protocol/openid-connect/token HTTP/1.0\\r\\n"
                                + "Host: keycloak:8180\\r\\nContent-Type: application/x-www-form-urlencoded\\r\\n"
                                + "Content-Length: %s\\r\\n\\r\\n%s' ${#body} \"$body\" >&3;"
                                + " cat <&3")
                .getStdout();
        String token = answer.replaceAll("(?s).*\"access_token\":\"([^\"]*)\".*", "$1");

        Map<?, ?> wallet = ledger.get()
                .uri("/v1/wallet")
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(Map.class);

        assertThat(claimsOf(token).get("iss")).isEqualTo(ISSUER);
        assertThat(wallet.get("accountId")).isEqualTo("00000000-0000-4000-a000-000000000010");
    }

    private static HttpResponse<String> authorizationRequest(String redirectUri, String pkceParameters)
            throws Exception {
        String query = "client_id=sagapay-frontend&response_type=code&scope=openid&redirect_uri="
                + URLEncoder.encode(redirectUri, StandardCharsets.UTF_8) + pkceParameters;
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(baseUrlOf("keycloak", KEYCLOAK_PORT)
                                        + "/realms/sagapay/protocol/openid-connect/auth?" + query))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("An authorization request with a redirect URI that is not registered is refused")
    void authorizationRequestWithAnUnregisteredRedirectUriIsRefused() throws Exception {
        HttpResponse<String> response = authorizationRequest(
                "http://localhost:9999/auth/callback",
                "&code_challenge=" + PKCE_CHALLENGE + "&code_challenge_method=S256");

        assertThat(response.statusCode()).isEqualTo(400);
        // The body is a Keycloak-generated HTML page with no stable marker beyond its text: the
        // substring names the refusal reason, the exact 400 status above tells refusal from redirect.
        assertThat(response.body()).contains("Invalid parameter: redirect_uri");
    }

    @Test
    @DisplayName("An authorization request without a PKCE challenge is sent back with an error")
    void authorizationRequestWithoutAPkceChallengeIsSentBackWithAnError() throws Exception {
        HttpResponse<String> response = authorizationRequest("http://localhost:8088/auth/callback", "");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow())
                .isEqualTo("http://localhost:8088/auth/callback?error=invalid_request"
                        + "&error_description=Missing+parameter%3A+code_challenge_method"
                        + "&iss=http%3A%2F%2Flocalhost%3A8180%2Frealms%2Fsagapay");
    }

    @Test
    @DisplayName("The running frontend client is public, standard flow only, with PKCE S256 required")
    void runningFrontendClientIsPublicStandardFlowOnlyWithPkceS256Required() {
        Map<?, ?> admin = keycloak.post()
                .uri("/realms/master/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body("grant_type=password&client_id=admin-cli&username=admin&password=compose-keycloak-password")
                .retrieve()
                .body(Map.class);

        List<?> clients = keycloak.get()
                .uri("/admin/realms/sagapay/clients?clientId=sagapay-frontend")
                .headers(headers -> headers.setBearerAuth((String) admin.get("access_token")))
                .retrieve()
                .body(List.class);
        Map<?, ?> client = (Map<?, ?>) clients.get(0);

        assertThat(client.get("publicClient")).isEqualTo(true);
        assertThat(client.get("standardFlowEnabled")).isEqualTo(true);
        assertThat(client.get("implicitFlowEnabled")).isEqualTo(false);
        assertThat(client.get("directAccessGrantsEnabled")).isEqualTo(false);
        assertThat(client.get("serviceAccountsEnabled")).isEqualTo(false);
        assertThat(((Map<?, ?>) client.get("attributes")).get("pkce.code.challenge.method"))
                .isEqualTo("S256");
    }

    @Test
    @DisplayName("The ledger answers a wallet read with the token owner's wallet, whatever account is named")
    void ledgerAnswersAWalletReadWithTheTokenOwnersWallet() {
        String marcoToken = tokenFor("marco");
        UUID marcoAccountId = E2ESupport.lookupAccountId(ledger, "marco", marcoToken);
        UUID inesAccountId = E2ESupport.lookupAccountId(ledger, "ines", marcoToken);

        Map<?, ?> wallet = ledger.get()
                .uri("/v1/wallet?accountId={id}", inesAccountId)
                .headers(headers -> headers.setBearerAuth(marcoToken))
                .retrieve()
                .body(Map.class);

        assertThat(wallet.get("accountId")).isEqualTo(marcoAccountId.toString());
    }

    private enum Service {
        TRANSFER_SERVICE("/v1/transfers"),
        LEDGER("/v1/wallet");

        private final String path;

        Service(String path) {
            this.path = path;
        }

        RestClient client() {
            return this == LEDGER ? ledger : orchestrator;
        }
    }

    private enum Credential {
        NO_TOKEN(null),
        GARBAGE_TOKEN("not-a-jwt");

        private final String bearer;

        Credential(String bearer) {
            this.bearer = bearer;
        }
    }

    private static Stream<Arguments> serviceAndCredential() {
        return Stream.of(Service.values())
                .flatMap(
                        service -> Stream.of(Credential.values()).map(credential -> Arguments.of(service, credential)));
    }

    @ParameterizedTest(name = "{0} with {1}")
    @MethodSource("serviceAndCredential")
    @Tag("M4-S05")
    @DisplayName("A service called directly refuses a call without a valid token")
    void serviceCalledDirectlyRefusesACallWithoutAValidToken(Service service, Credential credential) {
        assertThatThrownBy(() -> service.client()
                        .get()
                        .uri(service.path)
                        .headers(headers -> {
                            if (credential.bearer != null) {
                                headers.setBearerAuth(credential.bearer);
                            }
                        })
                        .retrieve()
                        .toBodilessEntity())
                .isInstanceOfSatisfying(
                        HttpClientErrorException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(401));
    }

    private static Map<String, Object> eventOf(ActivityStreamSupport.Event event) {
        return Map.of("name", event.name(), "data", event.data());
    }

    private static Map<String, Object> transferData(
            UUID transferId, String senderToken, UUID recipientId, String amount) {
        return Map.of(
                "transferId", transferId.toString(),
                "senderId", claimsOf(senderToken).get("sub"),
                "recipientId", recipientId.toString(),
                "amount", amount,
                "currency", "EUR");
    }

    @Test
    @Tag("M4-S36")
    @DisplayName("A transfer sent through the gateway is seen live")
    void transferSentThroughTheGatewayIsSeenLive() throws Exception {
        String senderToken = tokenFor("ines");
        UUID recipientId = E2ESupport.lookupAccountId(gateway, "marco", senderToken);
        try (ActivityStreamSupport.Stream stream = new ActivityStreamSupport.Stream(
                HttpClient.newHttpClient(), baseUrlOf("api-gateway", GATEWAY_PORT), senderToken)) {
            // A recipient the sender paid before.
            warmUp(stream, senderToken, recipientId);
            BigDecimal balanceBefore = walletBalance(senderToken);

            UUID transferId = send(gateway, senderToken, recipientId, "50.00");

            assertThat(eventOf(stream.take(1).get(0)))
                    .isEqualTo(Map.of(
                            "name",
                            "transfer.posted",
                            "data",
                            transferData(transferId, senderToken, recipientId, "50.0000")));
            assertThat(walletBalance(senderToken))
                    .isEqualByComparingTo(balanceBefore.subtract(new BigDecimal("50.00")));
        }
    }

    // The activity listener reads from the latest offset with a fresh group, so an event published
    // before its partitions are assigned is lost. Reading one small transfer's event off the
    // stream proves the listener is live before the test sends the transfer it is about.
    private static void warmUp(ActivityStreamSupport.Stream stream, String senderToken, UUID recipientId)
            throws Exception {
        UUID warmUp = send(gateway, senderToken, recipientId, "1.00");
        assertThat(eventOf(stream.take(1).get(0)))
                .isEqualTo(Map.of(
                        "name", "transfer.posted", "data", transferData(warmUp, senderToken, recipientId, "1.0000")));
    }

    private static BigDecimal walletBalance(String token) {
        Map<?, ?> wallet = gateway.get()
                .uri("/v1/wallet")
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(Map.class);
        return new BigDecimal((String) ((Map<?, ?>) wallet.get("balance")).get("amount"));
    }

    @Test
    @Tag("M4-S37")
    @DisplayName("A flagged transfer is confirmed through the gateway")
    void flaggedTransferIsConfirmedThroughTheGateway() throws Exception {
        // Nothing else of this class sends from hugo, so marco is a recipient hugo never paid; the
        // warm-up goes to ines so it leaves marco unknown.
        String senderToken = tokenFor("hugo");
        UUID recipientId = E2ESupport.lookupAccountId(gateway, "marco", senderToken);
        UUID warmUpRecipientId = E2ESupport.lookupAccountId(gateway, "ines", senderToken);
        try (ActivityStreamSupport.Stream stream = new ActivityStreamSupport.Stream(
                HttpClient.newHttpClient(), baseUrlOf("api-gateway", GATEWAY_PORT), senderToken)) {
            warmUp(stream, senderToken, warmUpRecipientId);

            Instant beforeSend = Instant.now();
            UUID transferId = send(gateway, senderToken, recipientId, "500.00");

            Map<String, Object> data = transferData(transferId, senderToken, recipientId, "500.0000");
            // The deadline depends on the clock: the other fields are compared whole.
            ActivityStreamSupport.Event blocked = stream.take(1).get(0);
            Map<Object, Object> blockedData = new HashMap<>(blocked.data());
            Object deadline = blockedData.remove("confirmationDeadline");
            assertThat(blocked.name()).isEqualTo("transfer.blocked");
            assertThat(blockedData).isEqualTo(data);
            // The window of this stack is 10 s (SAGA_CONFIRMATION_WINDOW_MS): the deadline lies
            // between the send and the receipt of the event plus that window.
            assertThat(Instant.parse((String) deadline))
                    .isAfter(beforeSend)
                    .isBeforeOrEqualTo(Instant.now().plusSeconds(10));
            assertThatThrownBy(() -> confirm(gateway, transferId, senderToken, "not-the-code"))
                    .isInstanceOfSatisfying(HttpClientErrorException.class, e -> {
                        assertThat(e.getStatusCode().value()).isEqualTo(422);
                        assertThat(e.getResponseBodyAs(Map.class).get("code")).isEqualTo("INVALID_VERIFICATION_CODE");
                    });
            assertThat(confirm(gateway, transferId, senderToken, VERIFICATION_CODE))
                    .isEqualTo(202);
            assertThat(eventOf(stream.take(1).get(0))).isEqualTo(Map.of("name", "transfer.posted", "data", data));
        }
    }

    @Test
    @Tag("M3-S42")
    @DisplayName("A flagged transfer confirmed with the configured code is posted")
    void flaggedTransferConfirmedWithTheConfiguredCodeIsPosted() {
        String senderToken = tokenFor("marco");
        UUID recipientId = E2ESupport.lookupAccountId(ledger, "ines", senderToken);

        UUID transferId = flaggedTransfer(senderToken, recipientId);
        E2ESupport.waitForStatus(orchestrator, transferId, "Bearer " + senderToken, "BLOCKED", WAIT);

        assertThat(confirm(transferId, senderToken)).isEqualTo(202);
        E2ESupport.waitForStatus(orchestrator, transferId, "Bearer " + senderToken, "POSTED", WAIT);
    }

    @Test
    @Tag("M3-S43")
    @DisplayName("A flagged transfer left alone expires")
    void flaggedTransferLeftAloneExpires() {
        String senderToken = tokenFor("marco");
        UUID recipientId = E2ESupport.lookupAccountId(ledger, "hugo", senderToken);

        UUID transferId = flaggedTransfer(senderToken, recipientId);
        Map<?, ?> failed = E2ESupport.waitForStatus(orchestrator, transferId, "Bearer " + senderToken, "FAILED", WAIT);

        assertThat(failed.get("failureReason")).isEqualTo("VERIFICATION_EXPIRED");
        assertThatThrownBy(() -> confirm(transferId, senderToken))
                .isInstanceOfSatisfying(HttpClientErrorException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(410);
                    assertThat(e.getResponseBodyAs(Map.class).get("code")).isEqualTo("VERIFICATION_EXPIRED");
                });
    }
}
