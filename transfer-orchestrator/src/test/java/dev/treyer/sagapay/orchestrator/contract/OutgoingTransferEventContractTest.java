package dev.treyer.sagapay.orchestrator.contract;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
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
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every event the orchestrator writes, through its outbox adapter and back from the database,
 * against its message in {@code events.asyncapi.yaml}.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OutgoingTransferEventContractTest {

    private static final ClosedEventSchemas SCHEMAS = ClosedEventSchemas.load();
    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

    @Autowired
    private OutgoingTransferEventPublishingPort outgoingTransferEventPublishing;

    @Autowired
    private JdbcTemplate jdbc;

    private static Transfer transfer() {
        return new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("25.0000"),
                "EUR",
                "rent",
                AT);
    }

    private static Arguments event(String name, Function<Transfer, OutgoingTransferEvent> build) {
        return Arguments.argumentSet(name, build, name.split(" ")[0]);
    }

    static Stream<Arguments> events() {
        Stream<Arguments> each = Stream.of(
                event("TransferInitiated", transfer -> new OutgoingTransferEvent.TransferInitiated(transfer, AT)),
                event("FundsReserved", transfer -> new OutgoingTransferEvent.FundsReserved(transfer, AT)),
                event("TransferPosted", transfer -> new OutgoingTransferEvent.TransferPosted(transfer, AT)),
                event(
                        "TransferBlocked",
                        transfer -> new OutgoingTransferEvent.TransferBlocked(
                                transfer, AT, Instant.parse("2026-12-01T10:02:00.123400Z"))));
        Stream<Arguments> failures = Arrays.stream(TransferFailureReason.values())
                .map(reason -> event(
                        "TransferFailed for " + reason,
                        transfer -> new OutgoingTransferEvent.TransferFailed(transfer, AT, reason)));
        return Stream.concat(each, failures);
    }

    @ParameterizedTest
    @MethodSource("events")
    @DisplayName("Every outgoing event is written under its message name with the data its contract declares")
    void everyOutgoingEventMatchesItsContract(Function<Transfer, OutgoingTransferEvent> build, String messageName) {
        Transfer transfer = transfer();

        outgoingTransferEventPublishing.enqueue(build.apply(transfer));

        Map<String, Object> row = jdbc.queryForMap(
                "select event_type, payload::text as payload from outbox where aggregate_id = ?", transfer.getId());
        assertThat(row.get("event_type")).isEqualTo(messageName);
        assertThat(SCHEMAS.validateData(messageName, (String) row.get("payload")))
                .isEmpty();
    }
}
