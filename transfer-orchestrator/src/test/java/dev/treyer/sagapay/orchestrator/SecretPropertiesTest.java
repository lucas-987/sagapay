package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.buildrules.secrets.SecretPropertyRules;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SecretPropertiesTest {

    @Test
    void theSecretsOfTheServiceAreReadFromTheEnvironmentOnly() {
        assertThat(SecretPropertyRules.listBreaches(Path.of("src/main/resources")))
                .isEmpty();
    }
}
