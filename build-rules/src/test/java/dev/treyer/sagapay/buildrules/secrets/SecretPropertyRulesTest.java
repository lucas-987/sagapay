package dev.treyer.sagapay.buildrules.secrets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SecretPropertyRulesTest {

    @TempDir
    private Path resources;

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "spring.datasource.password",
                "spring.flyway.placeholders.ledgerAppPassword",
                "ledger.auth.client-secret",
                "sagapay.fraud.verification-code",
                "api.access_token",
                "service.signing-key",
                "store.credentials"
            })
    void aKeyWhoseLastWordNamesASecretIsASecret(String key) {
        assertThat(SecretPropertyRules.isSecret(key)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "ledger.auth.token-uri",
                "spring.kafka.producer.key-serializer",
                "ledger.auth.client-id",
                "password.policy.length"
            })
    void aKeyWhoseLastWordNamesNoSecretIsNotASecret(String key) {
        assertThat(SecretPropertyRules.isSecret(key)).isFalse();
    }

    @Test
    void aSecretReadFromAnEnvironmentVariableWithNoDefaultPasses() throws IOException {
        write("application.properties", "spring.datasource.password=${LEDGER_APP_PASSWORD}\n");

        assertThat(SecretPropertyRules.listBreaches(resources)).isEmpty();
    }

    @Test
    void aSecretWithADefaultIsRefused() throws IOException {
        write("application.properties", "spring.datasource.password=${LEDGER_APP_PASSWORD:changeme}\n");

        assertThat(SecretPropertyRules.listBreaches(resources))
                .containsExactly("application.properties: spring.datasource.password is a secret:"
                        + " its value must be ${ENVIRONMENT_VARIABLE} with no default");
    }

    @Test
    void aSecretWithALiteralValueIsRefused() throws IOException {
        write("application.properties", "ledger.auth.client-secret=s3cr3t\n");

        assertThat(SecretPropertyRules.listBreaches(resources))
                .containsExactly("application.properties: ledger.auth.client-secret is a secret:"
                        + " its value must be ${ENVIRONMENT_VARIABLE} with no default");
    }

    @Test
    void aSecretBuiltFromAPlaceholderAndTextIsRefused() throws IOException {
        write("application.properties", "sagapay.fraud.verification-code=x${CODE}\n");

        assertThat(SecretPropertyRules.listBreaches(resources)).hasSize(1);
    }

    @Test
    void aScraperCredentialIsRefusedEvenAsAPlaceholder() throws IOException {
        write("application.properties", "scraper.username=${SCRAPER_USERNAME}\n");

        assertThat(SecretPropertyRules.listBreaches(resources))
                .containsExactly("application.properties: scraper.username sets the scraper's credential,"
                        + " which only the environment sets");
    }

    @Test
    void aValueThatIsNoSecretMayHaveADefault() throws IOException {
        write(
                "application.properties",
                "ledger.auth.token-uri=${OAUTH2_TOKEN_URI:http://keycloak:8180/token}\nserver.port=8080\n");

        assertThat(SecretPropertyRules.listBreaches(resources)).isEmpty();
    }

    @Test
    void theFileLocationOfAPrivateKeyPasses() throws IOException {
        write(
                "application.properties",
                "spring.ssl.bundle.pem.client.keystore.private-key=file:${CERTS_DIR:/etc/certs}/tls.key\n");

        assertThat(SecretPropertyRules.listBreaches(resources)).isEmpty();
    }

    @ParameterizedTest(name = "{0}={1} is refused")
    @CsvSource(
            delimiter = '|',
            value = {
                // Key material, not a location.
                "spring.ssl.bundle.pem.client.keystore.private-key | -----BEGIN PRIVATE KEY-----",
                "spring.ssl.bundle.pem.client.keystore.private-key | ${PRIVATE_KEY:fallback}",
                // Only the key of a certificate is given as a file.
                "spring.datasource.password | file:/etc/secrets/password"
            })
    void aSecretThatIsNotThePrivateKeyOfAFileIsRefused(String key, String value) throws IOException {
        write("application.properties", key + "=" + value + "\n");

        assertThat(SecretPropertyRules.listBreaches(resources))
                .containsExactly("application.properties: " + key
                        + " is a secret: its value must be ${ENVIRONMENT_VARIABLE} with no default");
    }

    @Test
    void theFileOfAProfileIsReadAndOtherFilesAreNot() throws IOException {
        write("application-local.properties", "spring.datasource.password=local\n");
        write("other.properties", "spring.datasource.password=other\n");

        assertThat(SecretPropertyRules.listBreaches(resources))
                .containsExactly("application-local.properties: spring.datasource.password is a secret:"
                        + " its value must be ${ENVIRONMENT_VARIABLE} with no default");
    }

    private void write(String file, String content) throws IOException {
        Files.writeString(resources.resolve(file), content);
    }
}
