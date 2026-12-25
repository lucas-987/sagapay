package dev.treyer.sagapay.ledger.security;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Certificates made for one run of the tests, so that no private key is committed: the local
 * authority and certificates of the Compose stack, from the script of the README, and a server
 * certificate the same authority signs for the address the tests reach.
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

    /**
     * A server certificate for the loopback address, which the certificate of the stack does not
     * name, signed by the authority of {@code authorityDirectory}: {@code tls.crt} and
     * {@code tls.key} in {@code directory}.
     */
    public static void issueLoopbackServer(Path authorityDirectory, Path directory) {
        try {
            Files.createDirectories(directory);
            Path extensions = Files.writeString(
                    directory.resolve("extensions.cnf"),
                    "extendedKeyUsage = serverAuth%nsubjectAltName = DNS:localhost,IP:127.0.0.1%n".formatted());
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
                    "/CN=keycloak",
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
                    "1",
                    "-extfile",
                    extensions.toString(),
                    "-out",
                    directory.resolve("tls.crt").toString()));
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
}
