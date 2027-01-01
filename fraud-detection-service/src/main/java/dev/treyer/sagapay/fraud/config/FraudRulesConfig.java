package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.fraud.application.service.FraudResultPurgeSettings;
import dev.treyer.sagapay.fraud.domain.FraudScorer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({
    FraudRulesProperties.class,
    OutboxProperties.class,
    OutboxPurgeProperties.class,
    KafkaRetryProperties.class
})
class FraudRulesConfig {

    @Bean
    FraudScorer fraudScorer(FraudRulesProperties properties) {
        return new FraudScorer(properties.toSettings());
    }

    @Bean
    FraudResultPurgeSettings fraudResultPurgeSettings(OutboxPurgeProperties properties) {
        return properties.toSettings();
    }
}
