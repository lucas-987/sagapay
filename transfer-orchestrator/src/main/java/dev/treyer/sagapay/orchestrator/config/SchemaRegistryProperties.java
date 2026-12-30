package dev.treyer.sagapay.orchestrator.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.net.URI;

/**
 * Where the schemas of the events are read, through the registry's own API (Confluent's serves only
 * the registration of the schemas and the CI check), and how long a call may take.
 */
@Validated
@ConfigurationProperties(prefix = "schema-registry")
public record SchemaRegistryProperties(
        @NotNull URI url, @Positive long timeoutMs) {}
