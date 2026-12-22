package dev.treyer.sagapay.ledger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeedPropertiesTest {

    @ParameterizedTest(name = "path \"{0}\"")
    @NullSource
    @ValueSource(strings = {"", " "})
    void aMissingOrBlankPathIsRefused(String path) {
        assertThatThrownBy(() -> new SeedProperties(path))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ledger.seed.manifest-path must be set: the local seed needs its manifest");
    }

    @Test
    void thePathIsBoundFromItsProperty() {
        var source = new MapConfigurationPropertySource(Map.of("ledger.seed.manifest-path", "/seed/manifest.json"));

        assertThat(new Binder(source).bind("ledger.seed", SeedProperties.class).get())
                .isEqualTo(new SeedProperties("/seed/manifest.json"));
    }
}
