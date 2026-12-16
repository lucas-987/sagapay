package dev.treyer.sagapay.ledger.adapter.in.grpc;

import com.google.protobuf.Timestamp;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.application.port.in.GetBalanceQuery;
import dev.treyer.sagapay.ledger.application.port.in.PostTransferUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ReleaseReservationUseCase;
import dev.treyer.sagapay.ledger.application.port.in.ReserveFundsUseCase;
import dev.treyer.sagapay.ledger.domain.ReservationResult;
import dev.treyer.sagapay.ledger.v1.*;
import io.grpc.stub.StreamObserver;
import org.springframework.grpc.server.service.GrpcService;

import java.time.Instant;
import java.util.UUID;

/** Exceptions are left to {@code LedgerGrpcExceptionAdvice}, which maps them to a
 * {@code Status}. */
@GrpcService
class LedgerGrpcAdapter extends LedgerServiceGrpc.LedgerServiceImplBase {

    private final ReserveFundsUseCase reserveFundsUseCase;
    private final PostTransferUseCase postTransferUseCase;
    private final ReleaseReservationUseCase releaseReservationUseCase;
    private final GetBalanceQuery getBalanceQuery;

    LedgerGrpcAdapter(
            ReserveFundsUseCase reserveFundsUseCase,
            PostTransferUseCase postTransferUseCase,
            ReleaseReservationUseCase releaseReservationUseCase,
            GetBalanceQuery getBalanceQuery) {
        this.reserveFundsUseCase = reserveFundsUseCase;
        this.postTransferUseCase = postTransferUseCase;
        this.releaseReservationUseCase = releaseReservationUseCase;
        this.getBalanceQuery = getBalanceQuery;
    }

    @Override
    public void reserveFunds(ReserveFundsRequest request, StreamObserver<ReserveFundsResponse> responseObserver) {
        var result = reserveFundsUseCase.reserveFunds(
                request.getTransferId(),
                parseUuid("fromAccountId", request.getFromAccountId()),
                parseUuid("toAccountId", request.getToAccountId()),
                moneyFromProtoMoney(request.getAmount()));

        ReserveFundsResponse response = switch (result) {
            case ReservationResult.Ok ok ->
                ReserveFundsResponse.newBuilder()
                        .setStatus(ReserveFundsResponse.Status.STATUS_OK)
                        .setReservationId(ok.reservationId().toString())
                        .setExpiresAt(timestampFromInstant(ok.expiresAt()))
                        .build();
            case ReservationResult.InsufficientFunds ignored ->
                ReserveFundsResponse.newBuilder()
                        .setStatus(ReserveFundsResponse.Status.STATUS_INSUFFICIENT_FUNDS)
                        .build();
        };
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    @Override
    public void postTransfer(PostTransferRequest request, StreamObserver<PostTransferResponse> responseObserver) {
        postTransferUseCase.postTransfer(
                request.getTransferId(),
                parseUuid("fromAccountId", request.getFromAccountId()),
                parseUuid("toAccountId", request.getToAccountId()),
                moneyFromProtoMoney(request.getAmount()));

        PostTransferResponse response =
                PostTransferResponse.newBuilder().setPosted(true).build();
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    @Override
    public void releaseReservation(
            ReleaseReservationRequest request, StreamObserver<ReleaseReservationResponse> responseObserver) {
        releaseReservationUseCase.releaseReservation(
                request.getTransferId(), parseUuid("reservationId", request.getReservationId()));
        responseObserver.onNext(ReleaseReservationResponse.newBuilder().build());
        responseObserver.onCompleted();
    }

    @Override
    public void getBalance(GetBalanceRequest request, StreamObserver<GetBalanceResponse> responseObserver) {
        Money balance = getBalanceQuery.getBalance(parseUuid("accountId", request.getAccountId()));
        responseObserver.onNext(GetBalanceResponse.newBuilder()
                .setBalance(protoMoneyFromMoney(balance))
                .build());
        responseObserver.onCompleted();
    }

    /** {@code UUID.fromString} throws a bare {@code IllegalArgumentException}, which no
     * handler maps: the caller would get UNKNOWN instead of INVALID_ARGUMENT. */
    private static UUID parseUuid(String field, String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new MalformedRequestException(field, value, e);
        }
    }

    private static Money moneyFromProtoMoney(dev.treyer.sagapay.common.v1.Money money) {
        // Same reason as parseUuid.
        try {
            return Money.newInstance(money.getAmount(), money.getCurrency());
        } catch (IllegalArgumentException e) {
            throw new MalformedRequestException("amount", money.getAmount() + " " + money.getCurrency(), e);
        }
    }

    private static Timestamp timestampFromInstant(Instant instant) {
        return Timestamp.newBuilder()
                .setSeconds(instant.getEpochSecond())
                .setNanos(instant.getNano())
                .build();
    }

    private static dev.treyer.sagapay.common.v1.Money protoMoneyFromMoney(Money money) {
        return dev.treyer.sagapay.common.v1.Money.newBuilder()
                .setCurrency(money.currency().getCurrencyCode())
                .setAmount(money.toPlainString())
                .build();
    }
}
