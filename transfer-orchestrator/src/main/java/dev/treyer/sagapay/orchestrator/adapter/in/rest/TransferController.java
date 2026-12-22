package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.application.port.in.AdvanceTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ConfirmTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.GetTransferQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.InitiateTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.PostClearedTransferUseCase;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferCursor;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import dev.treyer.sagapay.transfer.api.V1Api;
import dev.treyer.sagapay.transfer.model.ConfirmBlockedTransferRequest;
import dev.treyer.sagapay.transfer.model.InitiateTransferRequest;
import dev.treyer.sagapay.transfer.model.ListTransfers200Response;
import dev.treyer.sagapay.transfer.model.TransferDetail;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * The caller is the subject of the validated token. A user id is also its account id: the ledger
 * has no separate user entity.
 */
@RestController
public class TransferController implements V1Api {

    private final InitiateTransferUseCase initiateTransferUseCase;
    private final AdvanceTransferUseCase advanceTransferUseCase;
    private final ListTransfersQuery listTransfersQuery;
    private final GetTransferQuery getTransferQuery;
    private final ConfirmTransferUseCase confirmTransferUseCase;
    private final PostClearedTransferUseCase postClearedTransferUseCase;
    private final Executor executor;

    public TransferController(
            InitiateTransferUseCase initiateTransferUseCase,
            AdvanceTransferUseCase advanceTransferUseCase,
            ListTransfersQuery listTransfersQuery,
            GetTransferQuery getTransferQuery,
            ConfirmTransferUseCase confirmTransferUseCase,
            PostClearedTransferUseCase postClearedTransferUseCase,
            @Qualifier("applicationTaskExecutor") Executor applicationTaskExecutor) {
        this.initiateTransferUseCase = initiateTransferUseCase;
        this.advanceTransferUseCase = advanceTransferUseCase;
        this.listTransfersQuery = listTransfersQuery;
        this.getTransferQuery = getTransferQuery;
        this.confirmTransferUseCase = confirmTransferUseCase;
        this.postClearedTransferUseCase = postClearedTransferUseCase;
        this.executor = applicationTaskExecutor;
    }

    @Override
    public ResponseEntity<dev.treyer.sagapay.transfer.model.Transfer> initiateTransfer(
            UUID idempotencyKey, InitiateTransferRequest request) {
        UUID senderId = CallerIdentity.requireUserId();
        UUID recipientId = recipientIdFromString(request.getToUserId());
        Money amount = moneyFromRestMoney(request.getAmount());

        InitiateTransferUseCase.Result result = initiateTransferUseCase.initiateTransfer(
                senderId, senderId, recipientId, recipientId, amount, idempotencyKey, request.getNote());

        if (result.created()) {
            // The 202 does not wait for the ledger.
            UUID transferId = result.transfer().getId();
            executor.execute(() -> advanceTransferUseCase.advanceTransfer(transferId));
        }

        return ResponseEntity.accepted().body(restTransferFromTransfer(result.transfer(), senderId));
    }

    @Override
    public ResponseEntity<ListTransfers200Response> listTransfers(
            String direction, dev.treyer.sagapay.transfer.model.TransferStatus status, String cursor, Integer limit) {
        UUID userId = CallerIdentity.requireUserId();
        ListTransfersQuery.Direction dir = directionFromString(direction);
        TransferCursor after = cursor == null ? null : TransferCursorCodec.decode(cursor);

        dev.treyer.sagapay.orchestrator.domain.TransferStatus domainStatus;
        try {
            domainStatus = status == null
                    ? null
                    : dev.treyer.sagapay.orchestrator.domain.TransferStatus.valueOf(status.name());
        } catch (IllegalArgumentException e) {
            // A valid status that no transfer can have yet: empty page, not a 400.
            return ResponseEntity.ok(
                    new ListTransfers200Response().items(List.of()).nextCursor(null));
        }

        ListTransfersQuery.Page page = listTransfersQuery.listTransfers(userId, dir, domainStatus, after, limit);
        List<dev.treyer.sagapay.transfer.model.Transfer> items = page.items().stream()
                .map(item -> restTransferFromTransfer(item, userId))
                .toList();
        return ResponseEntity.ok(new ListTransfers200Response()
                .items(items)
                .nextCursor(page.next() == null ? null : TransferCursorCodec.encode(page.next())));
    }

    @Override
    public ResponseEntity<TransferDetail> getTransfer(UUID id) {
        UUID userId = CallerIdentity.requireUserId();
        GetTransferQuery.TransferWithSteps result = getTransferQuery.getTransfer(id, userId);
        Transfer transfer = result.transfer();

        TransferDetail detail = new TransferDetail(
                        transfer.getId(),
                        transfer.getSenderId().toString(),
                        restMoneyFromTransfer(transfer),
                        restStatusFromTransfer(transfer),
                        transfer.getCreatedAt().atOffset(ZoneOffset.UTC))
                .recipientId(transfer.getRecipientId().toString())
                .note(transfer.getNote())
                .failureReason(restFailureReasonFromTransfer(transfer, userId))
                .updatedAt(transfer.getUpdatedAt().atOffset(ZoneOffset.UTC))
                .confirmationDeadline(restInstantFromInstant(result.confirmationDeadline()))
                .steps(result.steps().stream()
                        .map(this::restTransferStepFromTransferSagaStep)
                        .toList());
        return ResponseEntity.ok(detail);
    }

    @Override
    public ResponseEntity<dev.treyer.sagapay.transfer.model.Transfer> confirmBlockedTransfer(
            UUID id, ConfirmBlockedTransferRequest request) {
        UUID senderId = CallerIdentity.requireUserId();
        Transfer transfer = confirmTransferUseCase.confirmTransfer(id, senderId, request.getVerificationToken());
        // The 202 means the transfer will be posted: it is CLEARED already, and the
        // resumption job posts it if this task is lost.
        executor.execute(() -> postClearedTransferUseCase.postClearedTransfer(id));
        return ResponseEntity.accepted().body(restTransferFromTransfer(transfer, senderId));
    }

    private static ListTransfersQuery.Direction directionFromString(String direction) {
        try {
            return ListTransfersQuery.Direction.valueOf(direction);
        } catch (IllegalArgumentException e) {
            throw new MalformedRequestException("direction", direction, e);
        }
    }

    private static UUID recipientIdFromString(String toUserId) {
        try {
            return UUID.fromString(toUserId);
        } catch (IllegalArgumentException e) {
            throw new MalformedRequestException("toUserId", toUserId, e);
        }
    }

    private static Money moneyFromRestMoney(dev.treyer.sagapay.transfer.model.Money money) {
        try {
            return Money.newInstance(money.getAmount(), money.getCurrency());
        } catch (IllegalArgumentException e) {
            throw new MalformedRequestException("amount", money.getAmount() + " " + money.getCurrency(), e);
        }
    }

    private static dev.treyer.sagapay.transfer.model.Money restMoneyFromTransfer(Transfer transfer) {
        return new dev.treyer.sagapay.transfer.model.Money(
                transfer.getCurrency(), transfer.getAmount().toPlainString());
    }

    private static OffsetDateTime restInstantFromInstant(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static String restFailureReasonFromTransfer(Transfer transfer, UUID userId) {
        return transfer.findFailureReasonVisibleTo(userId).map(Enum::name).orElse(null);
    }

    private static dev.treyer.sagapay.transfer.model.TransferStatus restStatusFromTransfer(Transfer transfer) {
        return dev.treyer.sagapay.transfer.model.TransferStatus.valueOf(
                transfer.getStatus().name());
    }

    private dev.treyer.sagapay.transfer.model.Transfer restTransferFromTransfer(Transfer transfer, UUID userId) {
        return new dev.treyer.sagapay.transfer.model.Transfer(
                        transfer.getId(),
                        transfer.getSenderId().toString(),
                        restMoneyFromTransfer(transfer),
                        restStatusFromTransfer(transfer),
                        transfer.getCreatedAt().atOffset(ZoneOffset.UTC))
                .recipientId(transfer.getRecipientId().toString())
                .note(transfer.getNote())
                .failureReason(restFailureReasonFromTransfer(transfer, userId))
                .updatedAt(transfer.getUpdatedAt().atOffset(ZoneOffset.UTC));
    }

    private dev.treyer.sagapay.transfer.model.TransferStep restTransferStepFromTransferSagaStep(TransferSagaStep step) {
        return new dev.treyer.sagapay.transfer.model.TransferStep()
                .at(step.at().atOffset(ZoneOffset.UTC))
                .step(dev.treyer.sagapay.transfer.model.TransferStepName.valueOf(
                        step.getName().name()))
                .outcome(dev.treyer.sagapay.transfer.model.TransferStepOutcome.valueOf(
                        step.getOutcome().name()));
    }
}
