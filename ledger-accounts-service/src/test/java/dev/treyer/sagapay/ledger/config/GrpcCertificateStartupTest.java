package dev.treyer.sagapay.ledger.config;

import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import io.grpc.BindableService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** The ledger never serves gRPC without the certificate, key and authority of the shipped settings. */
class GrpcCertificateStartupTest {

    @TempDir
    private Path directory;

    private void copyCertificates() throws IOException {
        for (String file : List.of("tls.crt", "tls.key", "ca.crt")) {
            Files.copy(
                    TestCertificates.shared().resolve("ledger-accounts-service").resolve(file),
                    directory.resolve(file));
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
    void aMissingFileStopsTheStart(String file, String ending) throws IOException {
        copyCertificates();
        Files.delete(directory.resolve(file));

        List<String> messages = new ArrayList<>();
        for (Throwable cause = startupFailure(); cause != null; cause = cause.getCause()) {
            messages.add(cause.toString());
        }

        assertThat(messages).anyMatch(message -> message.endsWith(ending.formatted(directory.resolve(file))));
    }

    static class Service {

        @Bean
        BindableService ledgerService() {
            return new LedgerServiceGrpc.LedgerServiceImplBase() {};
        }
    }
}
