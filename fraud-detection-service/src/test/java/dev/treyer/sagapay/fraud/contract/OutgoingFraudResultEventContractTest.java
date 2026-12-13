package dev.treyer.sagapay.fraud.contract;

import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every fraud result fraud writes, through its outbox adapter and back from the database, against
 * its message in {@code events.asyncapi.yaml}.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OutgoingFraudResultEventContractTest {

    private static final ClosedEventSchemas SCHEMAS = ClosedEventSchemas.load();
    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant AT = Instant.parse("2026-03-01T10:15:30.123400Z");

    @Autowired
    private FraudResultPublishingPort results;

    @Autowired
    private JdbcTemplate jdbc;

    private static Arguments result(String name, String messageName, Function<UUID, OutgoingFraudResultEvent> build) {
        return Arguments.argumentSet(name, build, messageName);
    }

    static Stream<Arguments> results() {
        Stream<Arguments> cleared = Stream.of(
                result(
                        "TransferCleared without reasons",
                        "TransferCleared",
                        transfer -> new OutgoingFraudResultEvent.TransferCleared(
                                transfer, SENDER, BigDecimal.ZERO, List.of(), "rules-v1", AT)),
                result(
                        "TransferCleared with a reason under the threshold",
                        "TransferCleared",
                        transfer -> new OutgoingFraudResultEvent.TransferCleared(
                                transfer,
                                SENDER,
                                new BigDecimal("0.40"),
                                List.of(FraudRule.VELOCITY),
                                "rules-v1",
                                AT)));
        Stream<Arguments> flaggedPerReason = Arrays.stream(FraudRule.values())
                .map(reason -> result(
                        "TransferFlagged for " + reason,
                        "TransferFlagged",
                        transfer -> new OutgoingFraudResultEvent.TransferFlagged(
                                transfer, SENDER, new BigDecimal("0.7000"), List.of(reason), "rules-v1", AT)));
        Stream<Arguments> flaggedForAll = Stream.of(result(
                "TransferFlagged for every reason",
                "TransferFlagged",
                transfer -> new OutgoingFraudResultEvent.TransferFlagged(
                        transfer, SENDER, BigDecimal.ONE, Arrays.asList(FraudRule.values()), "rules-v1", AT)));
        return Stream.of(cleared, flaggedPerReason, flaggedForAll).flatMap(Function.identity());
    }

    @ParameterizedTest
    @MethodSource("results")
    @DisplayName("Every fraud result is written under its message name with the data its contract declares")
    void everyFraudResultMatchesItsContract(Function<UUID, OutgoingFraudResultEvent> build, String messageName) {
        UUID transfer = UUID.randomUUID();

        results.enqueue(build.apply(transfer));

        Map<String, Object> row = jdbc.queryForMap(
                "select event_type, payload::text as payload from outbox where aggregate_id = ?", transfer);
        assertThat(row.get("event_type")).isEqualTo(messageName);
        assertThat(SCHEMAS.validateData(messageName, (String) row.get("payload")))
                .isEmpty();
    }
}
