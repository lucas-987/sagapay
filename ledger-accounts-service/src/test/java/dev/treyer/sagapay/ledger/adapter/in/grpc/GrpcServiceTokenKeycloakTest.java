package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The realm file as Compose imports it, in a real Keycloak: the ledger admits the token that the
 * orchestrator's certificate gets, refuses a user's token, and keeps admitting a valid token while
 * the identity provider is down. Heavy (a Keycloak container): not part of a quick loop. Ordered
 * because the last test stops Keycloak for good.
 */
@SpringBootTest
@AutoConfigureTestGrpcTransport
@Import({TestcontainersConfiguration.class, TestGrpcCertificateConfiguration.class})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GrpcServiceTokenKeycloakTest {

    private static final String RECIPIENT = UUID.randomUUID().toString();

    private static final String PUBLIC_ADDRESS = "http://localhost:8180";
    private static final String USER_PASSWORD = "keycloak-test-user-password";
    private static final Path REALM_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/keycloak/sagapay-realm.json");

    // The certificates of the run, so that the token Keycloak binds to the orchestrator's one is
    // presented with it. Keycloak's own is issued apart: other classes read the shared directory.
    private static final Path CERTIFICATES = TestCertificates.shared();
    private static final Path SERVER_CERTIFICATE = issueServerCertificate();

    private static final GenericContainer<?> KEYCLOAK = new GenericContainer<>("quay.io/keycloak/keycloak:26.8.4")
            .withCommand("start-dev", "--import-realm")
            .withEnv(Map.ofEntries(
                    Map.entry("KC_BOOTSTRAP_ADMIN_USERNAME", "admin"),
                    Map.entry("KC_BOOTSTRAP_ADMIN_PASSWORD", "keycloak-test-admin-password"),
                    // One issuer for the tokens of both addresses, as in Compose.
                    Map.entry("KC_HOSTNAME", PUBLIC_ADDRESS),
                    Map.entry("KC_HTTPS_CERTIFICATE_FILE", "/certs/tls.crt"),
                    Map.entry("KC_HTTPS_CERTIFICATE_KEY_FILE", "/certs/tls.key"),
                    Map.entry("KC_HTTPS_TRUST_STORE_FILE", "/certs/ca.crt"),
                    Map.entry("KC_HTTPS_TRUST_STORE_TYPE", "PEM"),
                    Map.entry("KC_HTTPS_CLIENT_AUTH", "request"),
                    Map.entry("MARCO_PASSWORD", USER_PASSWORD),
                    Map.entry("INES_PASSWORD", USER_PASSWORD),
                    Map.entry("HUGO_PASSWORD", USER_PASSWORD)))
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REALM_FILE), "/opt/keycloak/data/import/sagapay-realm.json")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(SERVER_CERTIFICATE.resolve("tls.crt"), 0644), "/certs/tls.crt")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(SERVER_CERTIFICATE.resolve("tls.key"), 0644), "/certs/tls.key")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(CERTIFICATES.resolve("ca/ca.crt"), 0644), "/certs/ca.crt")
            .withExposedPorts(8080, 8443)
            .waitingFor(Wait.forHttp("/realms/sagapay").forPort(8080).withStartupTimeout(Duration.ofMinutes(3)));

    static {
        KEYCLOAK.start();
    }

    private static Path issueServerCertificate() {
        try {
            Path directory = Files.createTempDirectory("keycloak-server-certs");
            TestCertificates.issueLoopbackServer(CERTIFICATES, directory);
            return directory;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String realmUrl() {
        return "http://%s:%d/realms/sagapay".formatted(KEYCLOAK.getHost(), KEYCLOAK.getMappedPort(8080));
    }

    @DynamicPropertySource
    static void realm(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> PUBLIC_ADDRESS + "/realms/sagapay");
        registry.add(
                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> realmUrl() + "/protocol/openid-connect/certs");
    }

    @Autowired
    private GrpcChannelFactory channelFactory;

    @Autowired
    private AccountJpaRepository accounts;

    private static String tokenWith(RestClient client, String realmUrl, MultiValueMap<String, String> form) {
        Map<?, ?> answer = client.post()
                .uri(realmUrl + "/protocol/openid-connect/token")
                .body(form)
                .retrieve()
                .body(Map.class);
        return (String) answer.get("access_token");
    }

    /** A token fetched as the orchestrator does: over TLS, with its certificate. */
    private static String orchestratorToken() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", "transfer-orchestrator");
        String certificates = "file:" + CERTIFICATES.resolve("transfer-orchestrator") + "/";
        SslBundle bundle = SslBundle.of(new PemSslStoreBundle(
                PemSslStoreDetails.forCertificate(certificates + "tls.crt").withPrivateKey(certificates + "tls.key"),
                PemSslStoreDetails.forCertificate(certificates + "ca.crt")));
        RestClient client = RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                        .sslContext(bundle.createSslContext())
                        .build()))
                .build();
        return tokenWith(
                client,
                "https://%s:%d/realms/sagapay".formatted(KEYCLOAK.getHost(), KEYCLOAK.getMappedPort(8443)),
                form);
    }

    private static String userToken() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", "sagapay-cli");
        form.add("username", "marco");
        form.add("password", USER_PASSWORD);
        return tokenWith(RestClient.create(), realmUrl(), form);
    }

    /** A reservation needs a recipient that exists. */
    private String existingRecipient() {
        UUID recipient = UUID.fromString(RECIPIENT);
        if (accounts.findById(recipient).isEmpty()) {
            accounts.save(new Account(recipient, "test-" + recipient, "Test Recipient", "EUR", BigDecimal.ZERO));
        }
        return RECIPIENT;
    }

    private ReserveFundsResponse reserve(String token) {
        UUID accountId = accounts.save(
                        new Account("test-" + UUID.randomUUID(), "Test User", "EUR", new BigDecimal("100.0000")))
                .getId();
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        return LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(accountId.toString())
                        .setToAccountId(existingRecipient())
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount("10.00")
                                .build())
                        .build());
    }

    @Test
    @Order(1)
    void theOrchestratorsClientObtainsATokenTheLedgerAccepts() {
        assertThat(reserve(orchestratorToken()).getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
    }

    @Test
    @Order(2)
    void aUserTokenOfTheSameRealmIsRefusedAsUnauthenticated() {
        assertThatThrownBy(() -> reserve(userToken()))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus())
                                .extracting(Status::getCode, Status::getDescription)
                                .containsExactly(Status.Code.UNAUTHENTICATED, "Authentication failed"));
    }

    @Test
    @Order(3)
    void theLedgerKeepsAcceptingAValidTokenWhileKeycloakIsDown() {
        String token = orchestratorToken();
        reserve(token);

        KEYCLOAK.stop();

        assertThat(reserve(token).getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
    }
}
