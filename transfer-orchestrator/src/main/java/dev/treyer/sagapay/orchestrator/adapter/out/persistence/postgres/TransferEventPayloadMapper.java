package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEvent;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;

/** The data of an event of {@code payments.transfers}: the record its Avro schema generates. */
final class TransferEventPayloadMapper {

    private TransferEventPayloadMapper() {}

    static SpecificRecord payloadFromOutgoingTransferEvent(OutgoingTransferEvent event) {
        Transfer transfer = event.transfer();
        // Written without an exponent, with the scale the transfer holds.
        String amount = transfer.getAmount().toPlainString();
        return switch (event) {
            case OutgoingTransferEvent.TransferInitiated initiated ->
                new TransferInitiated(
                        transfer.getId(),
                        transfer.getSenderId(),
                        transfer.getRecipientId(),
                        amount,
                        transfer.getCurrency());
            case OutgoingTransferEvent.FundsReserved reserved ->
                new FundsReserved(
                        transfer.getId(),
                        transfer.getSenderId(),
                        transfer.getRecipientId(),
                        amount,
                        transfer.getCurrency());
            case OutgoingTransferEvent.TransferPosted posted ->
                new TransferPosted(
                        transfer.getId(),
                        transfer.getSenderId(),
                        transfer.getRecipientId(),
                        amount,
                        transfer.getCurrency());
            case OutgoingTransferEvent.TransferBlocked blocked ->
                new TransferBlocked(
                        transfer.getId(),
                        transfer.getSenderId(),
                        transfer.getRecipientId(),
                        amount,
                        transfer.getCurrency(),
                        blocked.confirmationDeadline());
            case OutgoingTransferEvent.TransferFailed failed ->
                new TransferFailed(
                        transfer.getId(),
                        transfer.getSenderId(),
                        transfer.getRecipientId(),
                        amount,
                        transfer.getCurrency(),
                        FailureReason.valueOf(failed.reason().name()));
        };
    }
}
