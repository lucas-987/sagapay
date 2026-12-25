package dev.treyer.sagapay.orchestrator.security;

import io.grpc.ServerCredentials;
import io.grpc.TlsServerCredentials;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Certificates made for one run of the tests, so that no private key is committed: the local
 * authority and certificates of the Compose stack, from the script of the README, and others the
 * same authority signs for what the stack never issues.
 */
public final class TestCertificates {

    private static final String SCRIPT = "infra/scripts/certs/generate-certificates.sh";

    private TestCertificates() {}

    /** Issues the authority and the certificates of the stack into {@code directory}. */
    public static void generate(Path directory) {
        run(List.of(
                "sh",
                Paths.get(System.getProperty("user.dir"))
                        .getParent()
                        .resolve(SCRIPT)
                        .toString(),
                directory.toString()));
    }

    /** The authority and certificates of the stack, made once per JVM, on first use. */
    public static Path shared() {
        return Shared.DIRECTORY;
    }

    /** What a token bound to the certificate of {@code directory} carries (RFC 8705, x5t#S256). */
    public static String thumbprint(Path directory) {
        try (InputStream certificate = Files.newInputStream(directory.resolve("tls.crt"))) {
            byte[] encoded = CertificateFactory.getInstance("X.509")
                    .generateCertificate(certificate)
                    .getEncoded();
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(encoded));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (CertificateException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The directory of a ledger the tests reach on the loopback address, which the certificate of the
     * stack does not name: the shared authority signs one that does.
     */
    public static Path loopbackLedger() {
        return LoopbackLedger.DIRECTORY;
    }

    /** The TLS of a stand-in ledger on the loopback address, which requires a client certificate. */
    public static ServerCredentials loopbackLedgerCredentials() {
        try {
            return TlsServerCredentials.newBuilder()
                    .keyManager(
                            loopbackLedger().resolve("tls.crt").toFile(),
                            loopbackLedger().resolve("tls.key").toFile())
                    .trustManager(loopbackLedger().resolve("ca.crt").toFile())
                    .clientAuth(TlsServerCredentials.ClientAuth.REQUIRE)
                    .build();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A directory laid out as a service's ({@code tls.crt}, {@code tls.key}, {@code ca.crt}), its
     * certificate signed by the authority of {@code authorityDirectory}.
     */
    public static Path issue(
            Path authorityDirectory, Path directory, String commonName, String usage, String alternativeNames) {
        return issue(authorityDirectory, directory, commonName, usage, alternativeNames, 1);
    }

    /** A negative number of days makes a certificate that has already expired. */
    public static Path issue(
            Path authorityDirectory,
            Path directory,
            String commonName,
            String usage,
            String alternativeNames,
            int days) {
        try {
            Files.createDirectories(directory);
            Path extensions = Files.writeString(
                    directory.resolve("extensions.cnf"),
                    "extendedKeyUsage = %s%nsubjectAltName = %s%n".formatted(usage, alternativeNames));
            Path request = directory.resolve("tls.csr");
            run(List.of(
                    "openssl",
                    "req",
                    "-new",
                    "-newkey",
                    "ec",
                    "-pkeyopt",
                    "ec_paramgen_curve:P-384",
                    "-nodes",
                    "-subj",
                    "/CN=" + commonName,
                    "-keyout",
                    directory.resolve("tls.key").toString(),
                    "-out",
                    request.toString()));
            run(List.of(
                    "openssl",
                    "x509",
                    "-req",
                    "-in",
                    request.toString(),
                    "-CA",
                    authorityDirectory.resolve("ca/ca.crt").toString(),
                    "-CAkey",
                    authorityDirectory.resolve("ca/ca.key").toString(),
                    "-set_serial",
                    String.valueOf(System.nanoTime()),
                    "-days",
                    String.valueOf(days),
                    "-extfile",
                    extensions.toString(),
                    "-out",
                    directory.resolve("tls.crt").toString()));
            Files.copy(authorityDirectory.resolve("ca/ca.crt"), directory.resolve("ca.crt"));
            return directory;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void run(List<String> command) {
        try {
            Path output = Files.createTempFile("certificates", ".log");
            int status = new ProcessBuilder(new ArrayList<>(command))
                    .redirectErrorStream(true)
                    .redirectOutput(output.toFile())
                    .start()
                    .waitFor();
            if (status != 0) {
                throw new IllegalStateException(
                        command.getFirst() + " failed with status " + status + ": " + Files.readString(output));
            }
            Files.delete(output);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static final class Shared {

        private static final Path DIRECTORY = create();

        private static Path create() {
            try {
                Path directory = Files.createTempDirectory("orchestrator-certs");
                generate(directory);
                return directory;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private static final class LoopbackLedger {

        private static final Path DIRECTORY = create();

        private static Path create() {
            try {
                return issue(
                        shared(),
                        Files.createTempDirectory("ledger-server-cert"),
                        "ledger-accounts-service",
                        "serverAuth",
                        "DNS:localhost,IP:127.0.0.1");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
