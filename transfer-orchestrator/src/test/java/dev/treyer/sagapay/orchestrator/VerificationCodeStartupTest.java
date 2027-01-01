package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.orchestrator.security.TestCertificates;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Starts the application on the shipped {@code application.properties} alone: the test
 * configuration, which sets the code, is left out. */
class VerificationCodeStartupTest {

    private static final String SHIPPED_ONLY = "--spring.config.location=optional:classpath:/application.properties";
    // The other required settings are given, so the verification code is the only one missing.
    private static final String[] OTHER_SECRETS = {
        "--ORCHESTRATOR_DB_PASSWORD=owner", "--ORCHESTRATOR_APP_PASSWORD=application", "--scraper.password=scraper"
    };
    private static final String LEDGER_CLIENT_ID = "--ORCHESTRATOR_CLIENT_ID=orchestrator";

    @TempDir
    private static Path certificates;

    private static String ledgerCertificates;

    @BeforeAll
    static void issueCertificates() {
        TestCertificates.generate(certificates);
        ledgerCertificates = "--ORCHESTRATOR_CERTS_DIR=" + certificates.resolve("transfer-orchestrator");
    }

    @Test
    @Tag("M3-S28")
    @DisplayName("The service does not start without a verification code")
    void theServiceDoesNotStartWithoutAVerificationCode() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(
                        TransferOrchestratorApplication.class, TestcontainersConfiguration.class)
                .web(WebApplicationType.NONE)
                .environment(environmentWithoutTheProcessEnvironment());

        assertThatThrownBy(() -> application.run(arguments(SHIPPED_ONLY, LEDGER_CLIENT_ID, ledgerCertificates)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("missing or empty secrets: SAGAPAY_FRAUD_VERIFICATION_CODE");
    }

    private static String[] arguments(String... arguments) {
        return Stream.concat(Stream.of(OTHER_SECRETS), Stream.of(arguments)).toArray(String[]::new);
    }

    /** The variable may be set on the machine running the test: the process environment is left out. */
    private static StandardEnvironment environmentWithoutTheProcessEnvironment() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        return environment;
    }

    @Test
    void theCodeComesFromTheShippedConfigurationWhenTheVariableIsSet() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(
                        TransferOrchestratorApplication.class, TestcontainersConfiguration.class)
                .web(WebApplicationType.NONE);

        try (var context = application.run(arguments(
                SHIPPED_ONLY,
                LEDGER_CLIENT_ID,
                ledgerCertificates,
                "--SAGAPAY_FRAUD_VERIFICATION_CODE=from-the-environment"))) {
            assertThat(context.getEnvironment().getProperty("sagapay.fraud.verification-code"))
                    .isEqualTo("from-the-environment");
        }
    }
}
