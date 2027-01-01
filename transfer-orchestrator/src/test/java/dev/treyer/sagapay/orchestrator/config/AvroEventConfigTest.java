package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.common.event.SchemaRegistryUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Objects;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class AvroEventConfigTest {

    @Test
    void theStartGivesUpOnASilentRegistryAfterTheConfiguredTimeout() throws IOException {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            ApplicationContextRunner runner = new ApplicationContextRunner()
                    .withUserConfiguration(AvroEventConfig.class)
                    .withPropertyValues(
                            "schema-registry.url=http://127.0.0.1:" + silent.getLocalPort() + "/apis/registry/v3",
                            "schema-registry.timeout-ms=200");

            // Well under the default timeout, which a setting left unread would wait for.
            assertTimeoutPreemptively(
                    Duration.ofSeconds(4),
                    () -> runner.run(context -> assertThat(
                                    Stream.iterate(context.getStartupFailure(), Objects::nonNull, Throwable::getCause))
                            .anyMatch(cause -> cause instanceof SchemaRegistryUnavailableException)));
        }
    }
}
