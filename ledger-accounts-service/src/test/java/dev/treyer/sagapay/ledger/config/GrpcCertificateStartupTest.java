package dev.treyer.sagapay.ledger.config;

import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import io.grpc.BindableService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The ledger never serves gRPC without the certificate, key and authority of the shipped settings,
 * and nothing it says about a refused file holds the key.
 */
@ExtendWith(OutputCaptureExtension.class)
class GrpcCertificateStartupTest {

    @TempDir
    private Path directory;

    private final List<String> keyLines = new ArrayList<>();

    private void copyCertificates() throws IOException {
        for (String file : List.of("tls.crt", "tls.key", "ca.crt")) {
            Files.copy(
                    TestCertificates.shared().resolve("ledger-accounts-service").resolve(file),
                    directory.resolve(file));
        }
        recordKeyLines(directory.resolve("tls.key"));
    }

    /** What must appear in no message, whichever key a test leaves in the directory. */
    private void recordKeyLines(Path key) throws IOException {
        Files.readAllLines(key).stream()
                .filter(line -> !line.startsWith("-----"))
                .forEach(keyLines::add);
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

    /** The gRPC server wired from the shipped {@code application.properties}. */
    private Throwable startupFailure() {
        return catchThrowable(() -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(
                            Service.class,
                            GrpcCertificateReloadConfig.class,
                            GrpcServerAutoConfiguration.class,
                            SslAutoConfiguration.class,
                            PropertyPlaceholderAutoConfiguration.class)
                    .web(WebApplicationType.NONE)
                    .run(
                            "--spring.config.location=optional:classpath:/application.properties",
                            "--spring.config.import=optional:file:./no-such-file.properties",
                            "--spring.grpc.server.port=0",
                            "--LEDGER_CERTS_DIR=" + directory)) {
                assertThat(context.isRunning()).isTrue();
            }
        });
    }

    @Test
    void theServerStartsWithItsCertificateKeyAndAuthority() throws IOException {
        copyCertificates();

        assertThat(startupFailure()).isNull();
    }

    @ParameterizedTest(name = "without {0} the server does not start, and says which file")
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

    @ParameterizedTest(name = "with {0} holding no PEM content the server does not start")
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
    void aKeyThatIsNotTheCertificatesStopsTheStart(CapturedOutput output) throws IOException {
        copyCertificates();
        Files.copy(
                TestCertificates.shared().resolve("transfer-orchestrator/tls.key"),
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

    static class Service {

        @Bean
        BindableService ledgerService() {
            return new LedgerServiceGrpc.LedgerServiceImplBase() {};
        }
    }
}
