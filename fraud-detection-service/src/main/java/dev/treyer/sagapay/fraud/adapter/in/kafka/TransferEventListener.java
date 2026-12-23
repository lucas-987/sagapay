package dev.treyer.sagapay.fraud.adapter.in.kafka;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.common.event.TransferEventType;
import dev.treyer.sagapay.fraud.application.port.in.EvaluateTransferUseCase;
import dev.treyer.sagapay.fraud.application.port.in.RecordPostedTransferUseCase;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

@Component
public class TransferEventListener {

    private final EvaluateTransferUseCase evaluation;
    private final RecordPostedTransferUseCase postedTransfers;

    public TransferEventListener(EvaluateTransferUseCase evaluation, RecordPostedTransferUseCase postedTransfers) {
        this.evaluation = evaluation;
        this.postedTransfers = postedTransfers;
    }

    @KafkaListener(topics = "${kafka.topics.transfers}", groupId = "fraud-screening")
    public void onTransferEvent(TransferEventMessage message) {
        TransferEventMessage.Payload data = message.data();
        if (data == null) {
            throw new MalformedTransferEventException("transfer event has no data");
        }
        if (data.eventType() == null) {
            throw new MalformedTransferEventException("transfer event has no eventType");
        }
        if (TransferEventType.FUNDS_RESERVED.wireName().equals(data.eventType())) {
            evaluation.evaluateTransfer(transferWithReservedFundsFromPayload(message.id(), data));
        } else if (TransferEventType.TRANSFER_POSTED.wireName().equals(data.eventType())) {
            postedTransfers.recordPostedTransfer(
                    required(data.senderId(), "senderId"), required(data.recipientId(), "recipientId"));
        }
    }

    private static TransferWithReservedFunds transferWithReservedFundsFromPayload(
            UUID eventId, TransferEventMessage.Payload data) {
        return new TransferWithReservedFunds(
                required(eventId, "id"),
                required(data.transferId(), "transferId"),
                required(data.senderId(), "senderId"),
                required(data.recipientId(), "recipientId"),
                moneyOf(required(data.amount(), "amount"), required(data.currency(), "currency")));
    }

    private static Money moneyOf(BigDecimal amount, String currency) {
        try {
            return Money.newInstance(amount, currency);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new MalformedTransferEventException("FundsReserved event has an invalid amount or currency", e);
        }
    }

    private static <T> T required(T value, String field) {
        if (value == null) {
            throw new MalformedTransferEventException("transfer event has no " + field);
        }
        return value;
    }
}
