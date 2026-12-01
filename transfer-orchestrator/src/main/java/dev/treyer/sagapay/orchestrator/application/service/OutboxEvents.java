package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.common.event.TransferEventType;
import dev.treyer.sagapay.orchestrator.domain.FailureReason;
import dev.treyer.sagapay.orchestrator.domain.OutboxRow;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class OutboxEvents {

    private OutboxEvents() {}

    static OutboxRow forTransfer(JsonMapper jsonMapper, Transfer transfer, TransferEventType eventType, Instant now) {
        return row(jsonMapper, transfer, eventType, payload(transfer, eventType), now);
    }

    /** Carries the deadline of the confirmation step written in the same transaction. */
    static OutboxRow forBlockedTransfer(
            JsonMapper jsonMapper, Transfer transfer, Instant confirmationDeadline, Instant now) {
        Map<String, Object> payload = payload(transfer, TransferEventType.TRANSFER_BLOCKED);
        payload.put("confirmationDeadline", confirmationDeadline.toString());
        return row(jsonMapper, transfer, TransferEventType.TRANSFER_BLOCKED, payload, now);
    }

    /** Carries the same code as {@code transfers.failure_reason}, so consumers
     * can tell why without calling back the orchestrator. */
    static OutboxRow forFailedTransfer(JsonMapper jsonMapper, Transfer transfer, FailureReason reason, Instant now) {
        Map<String, Object> payload = payload(transfer, TransferEventType.TRANSFER_FAILED);
        payload.put("reason", reason.name());
        return row(jsonMapper, transfer, TransferEventType.TRANSFER_FAILED, payload, now);
    }

    private static Map<String, Object> payload(Transfer transfer, TransferEventType eventType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("transferId", transfer.getId().toString());
        payload.put("senderId", transfer.getSenderId().toString());
        payload.put("recipientId", transfer.getRecipientId().toString());
        payload.put("amount", transfer.getAmount().toPlainString());
        payload.put("currency", transfer.getCurrency());
        payload.put("eventType", eventType.wireName());
        return payload;
    }

    private static OutboxRow row(
            JsonMapper jsonMapper,
            Transfer transfer,
            TransferEventType eventType,
            Map<String, Object> payload,
            Instant now) {
        return new OutboxRow(
                UUID.randomUUID(),
                "Transfer",
                transfer.getId(),
                transfer.getSenderId().toString(),
                eventType.wireName(),
                jsonMapper.writeValueAsString(payload),
                null,
                now);
    }
}
