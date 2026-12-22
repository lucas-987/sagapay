package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import dev.treyer.sagapay.common.event.TransferEventType;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;

import java.time.Instant;
import java.util.UUID;

/**
 * The {@code data} of an event of {@code payments.transfers}: the fields every transfer event
 * carries, one record per event with the fields of its {@code <Event>Data} schema in {@code
 * events.asyncapi.yaml}. Events whose fields are the same keep a record each, since each says
 * something else.
 */
@JsonPropertyOrder({"transferId", "senderId", "recipientId", "amount", "currency", "eventType"})
sealed interface TransferEventPayload {

    UUID transferId();

    UUID senderId();

    UUID recipientId();

    String amount();

    String currency();

    /** The name of the event, fixed by each record so that no payload can carry another one. */
    @JsonProperty("eventType")
    String eventType();

    record TransferInitiatedPayload(UUID transferId, UUID senderId, UUID recipientId, String amount, String currency)
            implements TransferEventPayload {

        static TransferInitiatedPayload fromTransferInitiated(OutgoingTransferEvent.TransferInitiated event) {
            Transfer transfer = event.transfer();
            return new TransferInitiatedPayload(
                    transfer.getId(),
                    transfer.getSenderId(),
                    transfer.getRecipientId(),
                    amountOf(transfer),
                    transfer.getCurrency());
        }

        @Override
        public String eventType() {
            return TransferEventType.TRANSFER_INITIATED.wireName();
        }
    }

    record FundsReservedPayload(UUID transferId, UUID senderId, UUID recipientId, String amount, String currency)
            implements TransferEventPayload {

        static FundsReservedPayload fromFundsReserved(OutgoingTransferEvent.FundsReserved event) {
            Transfer transfer = event.transfer();
            return new FundsReservedPayload(
                    transfer.getId(),
                    transfer.getSenderId(),
                    transfer.getRecipientId(),
                    amountOf(transfer),
                    transfer.getCurrency());
        }

        @Override
        public String eventType() {
            return TransferEventType.FUNDS_RESERVED.wireName();
        }
    }

    record TransferPostedPayload(UUID transferId, UUID senderId, UUID recipientId, String amount, String currency)
            implements TransferEventPayload {

        static TransferPostedPayload fromTransferPosted(OutgoingTransferEvent.TransferPosted event) {
            Transfer transfer = event.transfer();
            return new TransferPostedPayload(
                    transfer.getId(),
                    transfer.getSenderId(),
                    transfer.getRecipientId(),
                    amountOf(transfer),
                    transfer.getCurrency());
        }

        @Override
        public String eventType() {
            return TransferEventType.TRANSFER_POSTED.wireName();
        }
    }

    record TransferBlockedPayload(
            UUID transferId,
            UUID senderId,
            UUID recipientId,
            String amount,
            String currency,
            Instant confirmationDeadline)
            implements TransferEventPayload {

        static TransferBlockedPayload fromTransferBlocked(OutgoingTransferEvent.TransferBlocked event) {
            Transfer transfer = event.transfer();
            return new TransferBlockedPayload(
                    transfer.getId(),
                    transfer.getSenderId(),
                    transfer.getRecipientId(),
                    amountOf(transfer),
                    transfer.getCurrency(),
                    event.confirmationDeadline());
        }

        @Override
        public String eventType() {
            return TransferEventType.TRANSFER_BLOCKED.wireName();
        }
    }

    record TransferFailedPayload(
            UUID transferId, UUID senderId, UUID recipientId, String amount, String currency, String reason)
            implements TransferEventPayload {

        static TransferFailedPayload fromTransferFailed(OutgoingTransferEvent.TransferFailed event) {
            Transfer transfer = event.transfer();
            return new TransferFailedPayload(
                    transfer.getId(),
                    transfer.getSenderId(),
                    transfer.getRecipientId(),
                    amountOf(transfer),
                    transfer.getCurrency(),
                    event.reason().name());
        }

        @Override
        public String eventType() {
            return TransferEventType.TRANSFER_FAILED.wireName();
        }
    }

    static TransferEventPayload fromOutgoingTransferEvent(OutgoingTransferEvent event) {
        return switch (event) {
            case OutgoingTransferEvent.TransferInitiated initiated ->
                TransferInitiatedPayload.fromTransferInitiated(initiated);
            case OutgoingTransferEvent.FundsReserved reserved -> FundsReservedPayload.fromFundsReserved(reserved);
            case OutgoingTransferEvent.TransferPosted posted -> TransferPostedPayload.fromTransferPosted(posted);
            case OutgoingTransferEvent.TransferBlocked blocked -> TransferBlockedPayload.fromTransferBlocked(blocked);
            case OutgoingTransferEvent.TransferFailed failed -> TransferFailedPayload.fromTransferFailed(failed);
        };
    }

    /** Written without an exponent, with the scale the transfer holds. */
    private static String amountOf(Transfer transfer) {
        return transfer.getAmount().toPlainString();
    }
}
