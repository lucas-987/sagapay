package dev.treyer.sagapay.fraud.adapter.in.kafka;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.common.event.AvroEventDecoder;
import dev.treyer.sagapay.common.event.CloudEventHeaders;
import dev.treyer.sagapay.common.event.UnreadableEventException;
import dev.treyer.sagapay.fraud.application.port.in.EvaluateTransferUseCase;
import dev.treyer.sagapay.fraud.application.port.in.RecordPostedTransferUseCase;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class TransferEventListener {

    private static final String FUNDS_RESERVED_TYPE = CloudEventHeaders.getEventType(FundsReserved.getClassSchema());
    private static final String TRANSFER_POSTED_TYPE = CloudEventHeaders.getEventType(TransferPosted.getClassSchema());

    private final AvroEventDecoder decoder;
    private final EvaluateTransferUseCase evaluation;
    private final RecordPostedTransferUseCase postedTransfers;

    public TransferEventListener(
            @Qualifier("transferEventDecoder") AvroEventDecoder decoder,
            EvaluateTransferUseCase evaluation,
            RecordPostedTransferUseCase postedTransfers) {
        this.decoder = decoder;
        this.evaluation = evaluation;
        this.postedTransfers = postedTransfers;
    }

    @KafkaListener(topics = "${kafka.topics.transfers}", groupId = "fraud-screening")
    public void onTransferEvent(ConsumerRecord<String, byte[]> record) {
        if (record.value() == null) {
            throw new MalformedTransferEventException("transfer event has no value");
        }
        String type = getHeaderValue(record, CloudEventHeaders.TYPE);
        // The other types of the topic, and other versions of these, are not screened: they are
        // acknowledged without decoding their data.
        if (FUNDS_RESERVED_TYPE.equals(type)) {
            evaluateReservedTransfer(record, type);
        } else if (TRANSFER_POSTED_TYPE.equals(type)) {
            recordPostedTransfer(record, type);
        }
    }

    private void evaluateReservedTransfer(ConsumerRecord<String, byte[]> record, String type) {
        UUID eventId = eventIdFromConsumerRecord(record);
        FundsReserved event = (FundsReserved) specificRecordFromConsumerRecord(record, type);
        evaluation.evaluateTransfer(new TransferWithReservedFunds(
                eventId,
                event.getTransferId(),
                event.getSenderId(),
                event.getRecipientId(),
                parseMoney(event.getAmount(), event.getCurrency())));
    }

    private void recordPostedTransfer(ConsumerRecord<String, byte[]> record, String type) {
        TransferPosted event = (TransferPosted) specificRecordFromConsumerRecord(record, type);
        // An event with an invalid amount is dead-lettered, although the history does not use it.
        parseMoney(event.getAmount(), event.getCurrency());
        postedTransfers.recordPostedTransfer(event.getSenderId(), event.getRecipientId());
    }

    private SpecificRecord specificRecordFromConsumerRecord(ConsumerRecord<String, byte[]> record, String type) {
        SpecificRecord event;
        try {
            event = decoder.decode(record.value());
        } catch (UnreadableEventException e) {
            throw new MalformedTransferEventException("transfer event is not readable", e);
        }
        if (!CloudEventHeaders.getEventType(event.getSchema()).equals(type)) {
            throw new MalformedTransferEventException("transfer event does not hold the event its type names");
        }
        return event;
    }

    private static UUID eventIdFromConsumerRecord(ConsumerRecord<String, byte[]> record) {
        String id = getHeaderValue(record, CloudEventHeaders.ID);
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new MalformedTransferEventException("transfer event has an invalid id", e);
        }
    }

    private static String getHeaderValue(ConsumerRecord<String, byte[]> record, String name) {
        return CloudEventHeaders.findHeaderValue(record.headers(), name)
                .orElseThrow(() -> new MalformedTransferEventException("transfer event has no " + name + " header"));
    }

    private static Money parseMoney(String amount, String currency) {
        try {
            return Money.newInstance(amount, currency);
        } catch (IllegalArgumentException e) {
            throw new MalformedTransferEventException("transfer event has an invalid amount or currency", e);
        }
    }
}
