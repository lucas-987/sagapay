package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * The encoder and the decoder load their schemas when they are created, so the service does not
 * become ready before it can handle its events without the registry.
 */
@Configuration
@EnableConfigurationProperties(SchemaRegistryProperties.class)
class AvroEventConfig {

    @Bean
    AvroSchemaRegistryClient schemaRegistryClient(SchemaRegistryProperties properties) {
        return new AvroSchemaRegistryClient(properties.url(), Duration.ofMillis(properties.timeoutMs()));
    }

    /** The events this service writes to its outbox. */
    @Bean
    AvroEventEncoder fraudResultEncoder(AvroSchemaRegistryClient registry) {
        return new AvroEventEncoder(registry, List.of(TransferCleared.class, TransferFlagged.class));
    }

    /** The events this service reads from {@code payments.transfers}. */
    @Bean
    AvroEventDecoder transferEventDecoder(AvroSchemaRegistryClient registry) {
        return new AvroEventDecoder(registry, List.of(FundsReserved.class, TransferPosted.class));
    }
}
