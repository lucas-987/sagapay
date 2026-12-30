package dev.treyer.sagapay.fraud.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaRegistryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Binding.class);

    @EnableConfigurationProperties({SchemaRegistryProperties.class, OutboxProperties.class})
    static class Binding {}

    @Test
    void theDefaultsOfTheRegistryAndOfTheOutboxAreLoadedFromApplicationProperties() {
        runner.run(context -> {
            assertThat(context.getBean(SchemaRegistryProperties.class))
                    .isEqualTo(
                            new SchemaRegistryProperties(URI.create("http://localhost:8084/apis/registry/v3"), 5000));
            assertThat(context.getBean(OutboxProperties.class)).isEqualTo(new OutboxProperties(500, 100, 65536));
        });
    }

    @Test
    void anOutboxThatWouldAcceptNoEventStopsTheStart() {
        runner.withPropertyValues("outbox.max-payload-bytes=0")
                .run(context ->
                        assertThat(context).getFailure().rootCause().hasMessageContaining("field 'maxPayloadBytes'"));
    }
}
