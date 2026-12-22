package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.activity.model.TransferBlockedData;
import dev.treyer.sagapay.activity.model.TransferBlockedEvent;
import dev.treyer.sagapay.activity.model.TransferFailedData;
import dev.treyer.sagapay.activity.model.TransferFailedEvent;
import dev.treyer.sagapay.activity.model.TransferPostedData;
import dev.treyer.sagapay.activity.model.TransferPostedEvent;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferEvent;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

/** The frames of {@code activity-stream.openapi.yaml}, built from the models generated from it. */
final class ActivityStreamFrameFactory {

    private ActivityStreamFrameFactory() {}

    static SseEmitter.SseEventBuilder sseEventFromTransferEvent(TransferEvent event) {
        String amount = event.amount().toPlainString();
        return switch (event.outcome()) {
            case POSTED -> {
                TransferPostedEvent frame = new TransferPostedEvent(
                        TransferPostedEvent.EventEnum.TRANSFER_POSTED,
                        event.eventId(),
                        new TransferPostedData(
                                event.transferId(), event.senderId(), event.recipientId(), amount, event.currency()));
                yield sseEvent(frame.getId(), frame.getEvent().getValue(), frame.getData());
            }
            case BLOCKED -> {
                TransferBlockedEvent frame = new TransferBlockedEvent(
                        TransferBlockedEvent.EventEnum.TRANSFER_BLOCKED,
                        event.eventId(),
                        new TransferBlockedData(
                                        event.transferId(),
                                        event.senderId(),
                                        event.recipientId(),
                                        amount,
                                        event.currency())
                                .confirmationDeadline(event.confirmationDeadline()));
                yield sseEvent(frame.getId(), frame.getEvent().getValue(), frame.getData());
            }
            case FAILED -> {
                TransferFailedEvent frame = new TransferFailedEvent(
                        TransferFailedEvent.EventEnum.TRANSFER_FAILED,
                        event.eventId(),
                        new TransferFailedData(
                                        event.transferId(),
                                        event.senderId(),
                                        event.recipientId(),
                                        amount,
                                        event.currency())
                                .cause(
                                        event.reason() == null
                                                ? null
                                                : event.reason().name()));
                yield sseEvent(frame.getId(), frame.getEvent().getValue(), frame.getData());
            }
        };
    }

    private static SseEmitter.SseEventBuilder sseEvent(UUID id, String name, Object data) {
        return SseEmitter.event().id(id.toString()).name(name).data(data, MediaType.APPLICATION_JSON);
    }
}
