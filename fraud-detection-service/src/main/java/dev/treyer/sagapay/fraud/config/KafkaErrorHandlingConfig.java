package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.fraud.adapter.in.kafka.MalformedTransferEventException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.Serializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.StringOrBytesSerializer;
import org.springframework.util.backoff.FixedBackOff;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Configuration
class KafkaErrorHandlingConfig implements DisposableBean {

    private final KafkaRetryProperties retry;
    private final List<DefaultKafkaProducerFactory<?, ?>> deadLetterProducers = new ArrayList<>();

    KafkaErrorHandlingConfig(KafkaRetryProperties retry) {
        this.retry = retry;
    }

    /**
     * A record reaches the recoverer with the key as a string and the value as the bytes it was
     * consumed with, which the dead-letter record repeats, headers included. The template is not a
     * bean, so that Boot keeps building its own producer for the outbox; its settings come from that
     * producer, which knows the broker address the application really connects to.
     */
    @Bean
    DefaultErrorHandler transferEventsErrorHandler(ProducerFactory<?, ?> producerFactory) {
        KafkaTemplate<Object, Object> deadLetterTemplate = new KafkaTemplate<>(deadLetterProducerFactory(
                producerFactory.getConfigurationProperties(),
                new StringOrBytesSerializer(),
                new StringOrBytesSerializer()));

        // Named <topic>.DLT, as the topic is created; Spring's default name is <topic>-dlt. It has
        // fewer partitions than the topic it shadows: -1 lets the producer pick one.
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                deadLetterTemplate, (record, exception) -> new TopicPartition(record.topic() + ".DLT", -1));
        DefaultErrorHandler handler =
                new DefaultErrorHandler(recoverer, new FixedBackOff(retry.intervalMs(), retry.attempts()));
        handler.addNotRetryableExceptions(MalformedTransferEventException.class);
        return handler;
    }

    @Override
    public void destroy() {
        deadLetterProducers.forEach(DefaultKafkaProducerFactory::destroy);
    }

    private <K, V> DefaultKafkaProducerFactory<K, V> deadLetterProducerFactory(
            Map<String, Object> properties, Serializer<K> keySerializer, Serializer<V> valueSerializer) {
        DefaultKafkaProducerFactory<K, V> factory = newProducerFactory(properties, keySerializer, valueSerializer);
        deadLetterProducers.add(factory);
        return factory;
    }

    // Package-private so that a test can substitute the factories and observe that they are closed.
    <K, V> DefaultKafkaProducerFactory<K, V> newProducerFactory(
            Map<String, Object> properties, Serializer<K> keySerializer, Serializer<V> valueSerializer) {
        return new DefaultKafkaProducerFactory<>(properties, keySerializer, valueSerializer);
    }
}
