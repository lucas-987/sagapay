package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The service does not start without a certificate and a key it can read, and nothing it says
 * about it holds the key.
 */
@ExtendWith(OutputCaptureExtension.class)
class LedgerCertificateStartupTest {

    private static final URI TOKEN_URI = URI.create("https://idp.test/token");

    @TempDir
    private static Path issued;

    @TempDir
    private Path directory;

    private final List<String> keyLines = new ArrayList<>();

    @BeforeAll
    static void issueCertificates() {
        TestCertificates.generate(issued);
    }

    /** A certificate directory as Compose mounts it, which each test then damages. */
    private void copyCertificates() throws IOException {
        for (String file : List.of("tls.crt", "tls.key", "ca.crt")) {
            Files.copy(issued.resolve("transfer-orchestrator").resolve(file), directory.resolve(file));
        }
        recordKeyLines(directory.resolve("tls.key"));
    }

    /** What must appear in no message, whichever key a test leaves in the directory. */
    private void recordKeyLines(Path key) throws IOException {
        Files.readAllLines(key).stream()
                .filter(line -> !line.startsWith("-----"))
                .forEach(keyLines::add);
    }

    private Throwable startupFailure() {
        return catchThrowable(() -> {
            try (ConfigurableApplicationContext context = LedgerTokenProviderContext.start(directory, TOKEN_URI)) {
                context.getBean(LedgerTokenProvider.class);
            }
        });
    }

    private static List<String> messagesOf(Throwable failure) {
        List<String> messages = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(cause.toString());
        }
        return messages;
    }

    private void assertNoKeyIn(Throwable failure, CapturedOutput output) {
        assertThat(keyLines).isNotEmpty();
        for (String line : keyLines) {
            assertThat(messagesOf(failure)).noneMatch(message -> message.contains(line));
            assertThat(output).doesNotContain(line);
        }
    }

    @Test
    void theServiceStartsWithItsCertificateKeyAndAuthority() throws IOException {
        copyCertificates();

        assertThat(startupFailure()).isNull();
    }

    @ParameterizedTest(name = "without {0} the service does not start, and says which file")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            value = {
                "tls.crt | Error reading certificate or key from file 'file:%s'",
                "tls.key | Error reading certificate or key from file 'file:%s'",
                // Nothing reads the authority before the files are watched for a renewal.
                "ca.crt | '%s' is neither a file nor a directory"
            })
    void aMissingFileStopsTheStart(String file, String ending, CapturedOutput output) throws IOException {
        copyCertificates();
        Files.delete(directory.resolve(file));

        Throwable failure = startupFailure();

        assertThat(messagesOf(failure))
                .anyMatch(message -> message.endsWith(ending.formatted(directory.resolve(file))));
        assertNoKeyIn(failure, output);
    }

    @ParameterizedTest(name = "with {0} holding no PEM content the service does not start")
    @CsvSource({
        "tls.crt, Missing certificates or unrecognized format",
        "tls.key, Missing private key or unrecognized format",
        "ca.crt, Missing certificates or unrecognized format"
    })
    void aFileThatIsNotPemStopsTheStart(String file, String cause, CapturedOutput output) throws IOException {
        copyCertificates();
        Files.writeString(directory.resolve(file), "not a PEM file");

        Throwable failure = startupFailure();

        assertThat(messagesOf(failure)).last().asString().endsWith(cause);
        assertNoKeyIn(failure, output);
    }

    @Test
    void aTruncatedKeyStopsTheStartWithoutShowingWhatIsLeftOfIt(CapturedOutput output) throws IOException {
        copyCertificates();
        List<String> lines = Files.readAllLines(directory.resolve("tls.key"));
        Files.write(directory.resolve("tls.key"), List.of(lines.get(0), lines.get(1), lines.getLast()));

        Throwable failure = startupFailure();

        assertThat(messagesOf(failure)).last().asString().endsWith("newLimit > capacity: (185 > 48)");
        assertNoKeyIn(failure, output);
    }

    @Test
    void aKeyThatIsNotTheCertificatesStopsTheStart(CapturedOutput output) throws IOException {
        copyCertificates();
        Files.copy(
                issued.resolve("ledger-accounts-service/tls.key"),
                directory.resolve("tls.key"),
                StandardCopyOption.REPLACE_EXISTING);
        recordKeyLines(directory.resolve("tls.key"));

        Throwable failure = startupFailure();

        assertThat(messagesOf(failure))
                .last()
                .asString()
                .endsWith("Private key in keystore matches none of the certificates in the chain");
        assertNoKeyIn(failure, output);
    }

    /** In the system's temporary directory: the permission has no effect on every file system. */
    @Test
    void aKeyThatMayNotBeReadStopsTheStart(CapturedOutput output) throws IOException {
        copyCertificates();
        Files.setPosixFilePermissions(directory.resolve("tls.key"), PosixFilePermissions.fromString("---------"));

        Throwable failure = startupFailure();

        assertThat(messagesOf(failure))
                .anyMatch(message -> message.endsWith(
                        "Error reading certificate or key from file 'file:" + directory.resolve("tls.key") + "'"));
        assertNoKeyIn(failure, output);
    }
}
