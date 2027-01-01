package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.AvroEventEncoder;
import dev.treyer.sagapay.common.event.AvroSchemaRegistryClient;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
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
    AvroEventEncoder transferEventEncoder(AvroSchemaRegistryClient registry) {
        return new AvroEventEncoder(
                registry,
                List.of(
                        TransferInitiated.class,
                        FundsReserved.class,
                        TransferPosted.class,
                        TransferBlocked.class,
                        TransferFailed.class));
    }

    /** The events read from {@code payments.fraud.results}. */
    @Bean
    AvroEventDecoder fraudResultDecoder(AvroSchemaRegistryClient registry) {
        return new AvroEventDecoder(registry, List.of(TransferCleared.class, TransferFlagged.class));
    }

    /** The events the activity stream reads. */
    @Bean
    AvroEventDecoder transferEventDecoder(AvroSchemaRegistryClient registry) {
        return new AvroEventDecoder(
                registry, List.of(TransferPosted.class, TransferBlocked.class, TransferFailed.class));
    }
}
