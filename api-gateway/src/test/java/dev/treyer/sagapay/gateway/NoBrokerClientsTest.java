package dev.treyer.sagapay.gateway;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The gateway consumes no events: no broker client is on its classpath. */
class NoBrokerClientsTest {

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {"org.apache.kafka.clients.consumer.KafkaConsumer", "org.springframework.kafka.core.KafkaTemplate"
            })
    void noKafkaClientIsOnTheClasspath(String className) {
        assertThatThrownBy(() -> Class.forName(className)).isInstanceOf(ClassNotFoundException.class);
    }
}
