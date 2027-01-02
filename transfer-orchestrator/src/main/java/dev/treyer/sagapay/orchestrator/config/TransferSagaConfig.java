package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.orchestrator.application.service.TransferEventPurgeSettings;
import dev.treyer.sagapay.orchestrator.application.service.TransferSagaSettings;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({
    TransferSagaProperties.class,
    OutboxProperties.class,
    OutboxPurgeProperties.class,
    LedgerProperties.class,
    KafkaRetryProperties.class
})
class TransferSagaConfig {

    @Bean
    TransferSagaSettings transferSagaSettings(TransferSagaProperties properties, LedgerProperties ledger) {
        return properties.computeSettings(ledger.grpc().deadlineMs());
    }

    @Bean
    TransferEventPurgeSettings transferEventPurgeSettings(OutboxPurgeProperties properties) {
        return properties.toSettings();
    }
}
