package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * The decoder loads its schemas when it is created, so the service does not become ready before it
 * can read its events without the registry.
 */
@Configuration
@EnableConfigurationProperties(SchemaRegistryProperties.class)
class AvroEventConfig {

    @Bean
    AvroSchemaRegistryClient schemaRegistryClient(SchemaRegistryProperties properties) {
        return new AvroSchemaRegistryClient(properties.url(), Duration.ofMillis(properties.timeoutMs()));
    }

    /** The events this service reads from {@code payments.transfers}. */
    @Bean
    AvroEventDecoder transferEventDecoder(AvroSchemaRegistryClient registry) {
        return new AvroEventDecoder(registry, List.of(FundsReserved.class, TransferPosted.class));
    }
}
