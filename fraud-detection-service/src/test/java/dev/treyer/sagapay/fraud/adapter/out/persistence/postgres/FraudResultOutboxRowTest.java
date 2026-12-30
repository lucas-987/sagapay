package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.trace.Traceparent;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FraudResultOutboxRowTest {

    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final byte[] PAYLOAD = {0, 0, 0, 0, 7, 42};
    private static final OutgoingFraudResultEvent EVENT = new OutgoingFraudResultEvent.TransferCleared(
            TRANSFER,
            UUID.fromString("11111111-1111-1111-1111-111111111111"),
            BigDecimal.ZERO,
            List.of(),
            "rules-v1",
            Instant.parse("2026-03-01T10:15:30Z"));

    private static FraudResultOutboxRow row(Optional<Traceparent> traceparent) {
        return FraudResultOutboxRow.fromOutgoingFraudResultEvent(EVENT, "TransferCleared.v1", PAYLOAD, traceparent);
    }

    @Test
    @DisplayName("A fraud result is written as one outbox row of the transfer, with its type and encoded record")
    void aResultIsWrittenAsOneRow() {
        FraudResultOutboxRow row = row(Optional.empty());

        assertThat(row)
                .extracting(
                        FraudResultOutboxRow::getAggregateType,
                        FraudResultOutboxRow::getAggregateId,
                        FraudResultOutboxRow::getEventType)
                .containsExactly("Transfer", TRANSFER, "TransferCleared.v1");
        assertThat(row.getPayload()).isEqualTo(PAYLOAD);
    }

    @Test
    @DisplayName("Each row gets an id of its own, the CloudEvent id of its publication")
    void eachRowGetsAnIdOfItsOwn() {
        assertThat(row(Optional.empty()).getId())
                .isNotNull()
                .isNotEqualTo(row(Optional.empty()).getId());
    }

    @Test
    @DisplayName("The traceparent current when the result is written is stored in its row")
    void theCurrentTraceparentIsStoredInTheRow() {
        Traceparent current = Traceparent.newInstance("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7", true);

        assertThat(row(Optional.of(current)).getTraceparent())
                .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    @Test
    @DisplayName("A result written outside any trace stores no traceparent")
    void aResultWrittenOutsideAnyTraceStoresNoTraceparent() {
        assertThat(row(Optional.empty()).getTraceparent()).isNull();
    }
}
