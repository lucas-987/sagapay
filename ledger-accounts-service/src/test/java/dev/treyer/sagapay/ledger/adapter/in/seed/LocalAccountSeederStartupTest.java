package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.config.SeedManifestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class LocalAccountSeederStartupTest {

    @TempDir
    Path directory;

    @Configuration
    @Import(LocalAccountSeeder.class)
    static class SeederConfiguration {

        @Bean
        AccountStorePort accountStore() {
            return mock(AccountStorePort.class);
        }
    }

    @Test
    @DisplayName("A missing manifest stops the application startup, naming its path")
    void aMissingManifestStopsTheStartupWithItsPath() {
        Path missing = directory.resolve("absent.json");

        assertThatThrownBy(() -> new SpringApplicationBuilder(SeederConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .profiles("local")
                        .properties("ledger.seed.manifest-path=" + missing)
                        .run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + missing + " cannot be read");
    }
}
