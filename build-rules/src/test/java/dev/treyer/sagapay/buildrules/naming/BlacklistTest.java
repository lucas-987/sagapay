package dev.treyer.sagapay.buildrules.naming;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** A word dropped from a list would otherwise leave the build green. */
class BlacklistTest {

    private static final Layer DOMAIN = Layer.of("base", "base.domain");
    private static final Layer ADAPTER = Layer.of("base", "base.adapter.out.persistence.postgres");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Jdbc",
                "Jpa",
                "Sql",
                "Postgres",
                "Redis",
                "Kafka",
                "Rabbit",
                "Amqp",
                "Grpc",
                "Rest",
                "Http",
                "Json",
                "Avro",
                "Proto",
                "Spring",
                "Micrometer",
                "Sse",
                "Dto",
                "Entity",
                "Impl"
            })
    void refusesATechnologyWordInTheCoreOnly(String word) {
        assertThat(Blacklist.breaches("Account" + word, DOMAIN)).containsExactly("holds the technology word " + word);
        assertThat(Blacklist.breaches("Account" + word, ADAPTER)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Sweep", "Sweeper"})
    void refusesASweepEverywhere(String word) {
        assertThat(Blacklist.breaches("Account" + word, DOMAIN)).containsExactly("holds the blacklisted word " + word);
        assertThat(Blacklist.breaches("Account" + word, ADAPTER)).containsExactly("holds the blacklisted word " + word);
    }
}
