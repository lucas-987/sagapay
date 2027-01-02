package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.treyer.sagapay.orchestrator.config.LedgerAuthProperties;
import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The provider against the realm file as Compose imports it, in a real Keycloak served over TLS as
 * in Compose: the client is authenticated by its certificate and its token is bound to it. Heavy (a
 * Keycloak container): not part of a quick loop.
 */
class SpringLedgerTokenProviderKeycloakTest {

    private static final Path REALM_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/keycloak/sagapay-realm.json");
    private static final String PUBLIC_ADDRESS = "http://localhost:8180";

    @TempDir
    private static Path certificates;

    @TempDir
    private static Path otherAuthority;

    private static GenericContainer<?> keycloak;

    @BeforeAll
    static void startKeycloak() {
        TestCertificates.generate(certificates);
        TestCertificates.generate(otherAuthority);
        // The test reaches Keycloak on the loopback address, which the certificate of the stack does
        // not name.
        Path server = TestCertificates.issue(
                certificates, certificates.resolve("server"), "keycloak", "serverAuth", "DNS:localhost,IP:127.0.0.1");
        keycloak = new GenericContainer<>("quay.io/keycloak/keycloak:26.8.4")
                .withCommand("start-dev", "--import-realm")
                .withEnv(Map.ofEntries(
                        Map.entry("KC_BOOTSTRAP_ADMIN_USERNAME", "admin"),
                        Map.entry("KC_BOOTSTRAP_ADMIN_PASSWORD", "keycloak-test-admin-password"),
                        Map.entry("KC_HOSTNAME", PUBLIC_ADDRESS),
                        Map.entry("KC_HTTPS_CERTIFICATE_FILE", "/certs/tls.crt"),
                        Map.entry("KC_HTTPS_CERTIFICATE_KEY_FILE", "/certs/tls.key"),
                        Map.entry("KC_HTTPS_TRUST_STORE_FILE", "/certs/ca.crt"),
                        Map.entry("KC_HTTPS_TRUST_STORE_TYPE", "PEM"),
                        Map.entry("KC_HTTPS_CLIENT_AUTH", "request"),
                        Map.entry("MARCO_PASSWORD", "unused"),
                        Map.entry("INES_PASSWORD", "unused"),
                        Map.entry("HUGO_PASSWORD", "unused")))
                .withCopyFileToContainer(
                        MountableFile.forHostPath(REALM_FILE), "/opt/keycloak/data/import/sagapay-realm.json")
                .withCopyFileToContainer(MountableFile.forHostPath(server.resolve("tls.crt"), 0644), "/certs/tls.crt")
                .withCopyFileToContainer(MountableFile.forHostPath(server.resolve("tls.key"), 0644), "/certs/tls.key")
                .withCopyFileToContainer(MountableFile.forHostPath(server.resolve("ca.crt"), 0644), "/certs/ca.crt")
                .withExposedPorts(8080, 8443)
                .waitingFor(Wait.forHttp("/realms/sagapay").forPort(8080).withStartupTimeout(Duration.ofMinutes(3)));
        keycloak.start();
    }

    @AfterAll
    static void stopKeycloak() {
        keycloak.stop();
    }

    private static URI tokenUri() {
        return URI.create("https://%s:%d/realms/sagapay/protocol/openid-connect/token"
                .formatted(keycloak.getHost(), keycloak.getMappedPort(8443)));
    }

    private static Path orchestrator() {
        return certificates.resolve("transfer-orchestrator");
    }

    private static String fetchToken(Path directory) {
        try (ConfigurableApplicationContext context = LedgerTokenProviderContext.start(directory, tokenUri())) {
            return context.getBean(LedgerTokenProvider.class).token();
        }
    }

    private static JWTClaimsSet fetchClaims() {
        try {
            return SignedJWT.parse(fetchToken(orchestrator())).getJWTClaimsSet();
        } catch (java.text.ParseException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The {@code x5t#S256} of RFC 8705: the SHA-256 digest of the certificate's DER encoding. */
    private static String thumbprint(Path certificate) throws Exception {
        try (InputStream in = Files.newInputStream(certificate)) {
            byte[] der = CertificateFactory.getInstance("X.509")
                    .generateCertificate(in)
                    .getEncoded();
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(der));
        }
    }

    @Test
    void theTokenNamesTheLedgerAsAudienceAndCarriesTheLedgerScope() {
        JWTClaimsSet claims = fetchClaims();

        assertThat(claims.getIssuer()).isEqualTo(PUBLIC_ADDRESS + "/realms/sagapay");
        assertThat(claims.getAudience()).containsExactly("ledger-accounts-service");
        assertThat(claims.getClaim("scope")).isEqualTo("ledger:write");
    }

    @Test
    void theTokenIsBoundToTheCertificateOfTheOrchestrator() throws Exception {
        assertThat(fetchClaims().getClaim("cnf"))
                .isEqualTo(Map.of("x5t#S256", thumbprint(orchestrator().resolve("tls.crt"))));
    }

    @Test
    void theTokenExpiresFiveMinutesAfterItIsIssued() {
        JWTClaimsSet claims = fetchClaims();

        assertThat(Duration.between(
                        claims.getIssueTime().toInstant(),
                        claims.getExpirationTime().toInstant()))
                .isEqualTo(Duration.ofMinutes(5));
    }

    /** The service does not start without a certificate, so the provider is given a bundle with trust only. */
    @Test
    void aRequestWithoutACertificateIsRefused() {
        SslBundle trustOnly = SslBundle.of(new PemSslStoreBundle(
                null, PemSslStoreDetails.forCertificate("file:" + orchestrator().resolve("ca.crt"))));
        SslBundles bundles = new DefaultSslBundleRegistry("ledger-auth", trustOnly);
        LedgerTokenProvider provider = new SpringLedgerTokenProvider(
                new LedgerAuthProperties("transfer-orchestrator", tokenUri(), 30_000, 5000, "ledger-auth"),
                Clock.systemUTC(),
                bundles);

        assertThatThrownBy(provider::token)
                .isInstanceOf(LedgerTokenUnavailableException.class)
                .hasMessage("token endpoint answered HTTP 401");
    }

    @ParameterizedTest(name = "a certificate of the same authority for {0} is refused")
    @ValueSource(strings = {"transfer-orchestrator-2", "ledger-accounts-service"})
    void aCertificateWithAnotherSubjectIsRefused(String subject) {
        Path other = TestCertificates.issue(
                certificates, certificates.resolve("subject-" + subject), subject, "clientAuth", "DNS:" + subject);

        assertThatThrownBy(() -> fetchToken(other))
                .isInstanceOf(LedgerTokenUnavailableException.class)
                .hasMessage("token endpoint answered HTTP 401");
    }

    @Test
    void aCertificateOfAnotherAuthorityIsRefused(@TempDir Path directory) throws IOException {
        Path foreign = otherAuthority.resolve("transfer-orchestrator");
        Files.copy(foreign.resolve("tls.crt"), directory.resolve("tls.crt"));
        Files.copy(foreign.resolve("tls.key"), directory.resolve("tls.key"));
        // Keycloak itself is still trusted: only the client's certificate comes from elsewhere.
        Files.copy(orchestrator().resolve("ca.crt"), directory.resolve("ca.crt"), StandardCopyOption.REPLACE_EXISTING);

        // Both authorities bear the same name, so the client offers its certificate and Keycloak ends
        // the handshake.
        assertThatThrownBy(() -> fetchToken(directory))
                .isInstanceOf(LedgerTokenUnavailableException.class)
                .hasMessage("token endpoint unreachable");
    }

    @Test
    void anExpiredCertificateIsRefused() {
        Path expired = TestCertificates.issue(
                certificates,
                certificates.resolve("expired"),
                "transfer-orchestrator",
                "clientAuth",
                "DNS:transfer-orchestrator",
                -1);

        assertThatThrownBy(() -> fetchToken(expired))
                .isInstanceOf(LedgerTokenUnavailableException.class)
                .hasMessage("token endpoint unreachable");
    }

    @Test
    void aKeycloakWhoseAuthorityIsNotTheLocalOneIsNotTrusted(@TempDir Path directory) throws IOException {
        Files.copy(orchestrator().resolve("tls.crt"), directory.resolve("tls.crt"));
        Files.copy(orchestrator().resolve("tls.key"), directory.resolve("tls.key"));
        Files.copy(otherAuthority.resolve("transfer-orchestrator/ca.crt"), directory.resolve("ca.crt"));

        assertThatThrownBy(() -> fetchToken(directory))
                .isInstanceOf(LedgerTokenUnavailableException.class)
                .hasMessage("token endpoint unreachable");
    }
}
