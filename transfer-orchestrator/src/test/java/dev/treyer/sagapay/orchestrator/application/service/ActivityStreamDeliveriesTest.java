package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent.Outcome;
import dev.treyer.sagapay.orchestrator.domain.TransferFailureReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityStreamDeliveriesTest {

    private static final UUID EVENT_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID TRANSFER_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID SENDER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID RECIPIENT = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final BigDecimal AMOUNT = new BigDecimal("80.0000");

    private static TransferEvent event(Outcome outcome, UUID sender, UUID recipient, TransferFailureReason reason) {
        return new TransferEvent(EVENT_ID, outcome, TRANSFER_ID, sender, recipient, AMOUNT, "EUR", reason, null);
    }

    private static TransferEvent pushed(Outcome outcome, UUID recipient, TransferFailureReason cause) {
        return new TransferEvent(EVENT_ID, outcome, TRANSFER_ID, SENDER, recipient, AMOUNT, "EUR", cause, null);
    }

    private static TransferEvent blockedWithDeadline(UUID sender, UUID recipient, Instant deadline) {
        return new TransferEvent(
                EVENT_ID, Outcome.BLOCKED, TRANSFER_ID, sender, recipient, AMOUNT, "EUR", null, deadline);
    }

    @ParameterizedTest
    @EnumSource(
            value = Outcome.class,
            names = {"POSTED", "BLOCKED"})
    @DisplayName("A posted or blocked transfer is pushed to its sender and its recipient")
    void aPostedOrBlockedTransferIsPushedToBothParties(Outcome outcome) {
        List<ActivityStreamDeliveries.Delivery> deliveries =
                ActivityStreamDeliveries.listDeliveriesOf(event(outcome, SENDER, RECIPIENT, null));

        assertThat(deliveries)
                .containsExactly(
                        new ActivityStreamDeliveries.Delivery(SENDER, pushed(outcome, RECIPIENT, null)),
                        new ActivityStreamDeliveries.Delivery(RECIPIENT, pushed(outcome, RECIPIENT, null)));
    }

    @Test
    @DisplayName("A failed transfer is pushed with its cause to the sender and without it to the recipient")
    void aFailedTransferCarriesItsCauseToTheSenderOnly() {
        List<ActivityStreamDeliveries.Delivery> deliveries = ActivityStreamDeliveries.listDeliveriesOf(
                event(Outcome.FAILED, SENDER, RECIPIENT, TransferFailureReason.INSUFFICIENT_FUNDS));

        assertThat(deliveries)
                .containsExactly(
                        new ActivityStreamDeliveries.Delivery(
                                SENDER, pushed(Outcome.FAILED, RECIPIENT, TransferFailureReason.INSUFFICIENT_FUNDS)),
                        new ActivityStreamDeliveries.Delivery(RECIPIENT, pushed(Outcome.FAILED, RECIPIENT, null)));
    }

    @Test
    @DisplayName("A failure published without a reason is pushed without a cause to both parties")
    void aFailureWithoutAReasonHasNoCause() {
        List<ActivityStreamDeliveries.Delivery> deliveries =
                ActivityStreamDeliveries.listDeliveriesOf(event(Outcome.FAILED, SENDER, RECIPIENT, null));

        assertThat(deliveries)
                .containsExactly(
                        new ActivityStreamDeliveries.Delivery(SENDER, pushed(Outcome.FAILED, RECIPIENT, null)),
                        new ActivityStreamDeliveries.Delivery(RECIPIENT, pushed(Outcome.FAILED, RECIPIENT, null)));
    }

    @Test
    @DisplayName("A transfer between a user and themselves is pushed once, with the cause")
    void aTransferToSelfIsPushedOnceWithTheCause() {
        assertThat(ActivityStreamDeliveries.listDeliveriesOf(
                        event(Outcome.FAILED, SENDER, SENDER, TransferFailureReason.POST_REJECTED)))
                .containsExactly(new ActivityStreamDeliveries.Delivery(
                        SENDER, pushed(Outcome.FAILED, SENDER, TransferFailureReason.POST_REJECTED)));
    }

    @Test
    @DisplayName("A posted transfer between a user and themselves is pushed once")
    void aPostedTransferToSelfIsPushedOnce() {
        assertThat(ActivityStreamDeliveries.listDeliveriesOf(event(Outcome.POSTED, SENDER, SENDER, null)))
                .containsExactly(new ActivityStreamDeliveries.Delivery(SENDER, pushed(Outcome.POSTED, SENDER, null)));
    }

    @Test
    @DisplayName(
            "A blocked transfer is pushed with its confirmation deadline to the sender and without it to the recipient")
    void aBlockedTransferCarriesItsDeadlineToTheSenderOnly() {
        Instant deadline = Instant.parse("2026-11-01T10:02:00.123456Z");

        assertThat(ActivityStreamDeliveries.listDeliveriesOf(blockedWithDeadline(SENDER, RECIPIENT, deadline)))
                .containsExactly(
                        new ActivityStreamDeliveries.Delivery(SENDER, blockedWithDeadline(SENDER, RECIPIENT, deadline)),
                        new ActivityStreamDeliveries.Delivery(RECIPIENT, pushed(Outcome.BLOCKED, RECIPIENT, null)));
    }

    @Test
    @DisplayName("A blocked transfer between a user and themselves is pushed once, with its confirmation deadline")
    void aBlockedTransferToSelfIsPushedOnceWithItsDeadline() {
        Instant deadline = Instant.parse("2026-11-01T10:02:00Z");

        assertThat(ActivityStreamDeliveries.listDeliveriesOf(blockedWithDeadline(SENDER, SENDER, deadline)))
                .containsExactly(
                        new ActivityStreamDeliveries.Delivery(SENDER, blockedWithDeadline(SENDER, SENDER, deadline)));
    }
}
