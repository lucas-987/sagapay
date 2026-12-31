package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.orchestrator.application.LogFields;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.core.registry.EntryAddedEvent;
import io.github.resilience4j.core.registry.EntryRemovedEvent;
import io.github.resilience4j.core.registry.EntryReplacedEvent;
import io.github.resilience4j.core.registry.RegistryEventConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static net.logstash.logback.argument.StructuredArguments.kv;

@Configuration
class CircuitBreakerLoggingConfig {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreakerLoggingConfig.class);

    @Bean
    RegistryEventConsumer<CircuitBreaker> circuitBreakerTransitionLogger() {
        return new RegistryEventConsumer<>() {
            @Override
            public void onEntryAddedEvent(EntryAddedEvent<CircuitBreaker> event) {
                logTransitions(event.getAddedEntry());
            }

            @Override
            public void onEntryRemovedEvent(EntryRemovedEvent<CircuitBreaker> event) {}

            @Override
            public void onEntryReplacedEvent(EntryReplacedEvent<CircuitBreaker> event) {
                logTransitions(event.getNewEntry());
            }
        };
    }

    private static void logTransitions(CircuitBreaker circuitBreaker) {
        circuitBreaker
                .getEventPublisher()
                .onStateTransition(event -> log.warn(
                        "circuit breaker state changed",
                        kv(LogFields.CIRCUIT_BREAKER_NAME, event.getCircuitBreakerName()),
                        kv(
                                LogFields.CIRCUIT_BREAKER_PREVIOUS_STATE,
                                event.getStateTransition().getFromState()),
                        kv(
                                LogFields.CIRCUIT_BREAKER_NEW_STATE,
                                event.getStateTransition().getToState())));
    }
}
