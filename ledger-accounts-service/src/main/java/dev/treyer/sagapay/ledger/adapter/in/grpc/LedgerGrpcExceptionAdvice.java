package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.domain.AmountNotPositiveException;
import dev.treyer.sagapay.ledger.domain.CurrencyMismatchException;
import dev.treyer.sagapay.ledger.domain.ReservationNotMatchedException;
import dev.treyer.sagapay.ledger.domain.TransferIdempotencyConflictException;
import io.grpc.Status;
import org.springframework.grpc.server.advice.GrpcAdvice;
import org.springframework.grpc.server.advice.GrpcExceptionHandler;

/** Must be {@code public}: the handler methods are invoked reflectively without
 * {@code setAccessible}. */
@GrpcAdvice
public class LedgerGrpcExceptionAdvice {

    @GrpcExceptionHandler(AccountNotFoundException.class)
    public Status statusFromAccountNotFoundException(AccountNotFoundException e) {
        return Status.NOT_FOUND.withDescription(e.getMessage());
    }

    @GrpcExceptionHandler(CurrencyMismatchException.class)
    public Status statusFromCurrencyMismatchException(CurrencyMismatchException e) {
        return Status.INVALID_ARGUMENT.withDescription(e.getMessage());
    }

    @GrpcExceptionHandler(AmountNotPositiveException.class)
    public Status statusFromAmountNotPositiveException(AmountNotPositiveException e) {
        return Status.INVALID_ARGUMENT.withDescription(e.getMessage());
    }

    @GrpcExceptionHandler(MalformedRequestException.class)
    public Status statusFromMalformedRequestException(MalformedRequestException e) {
        return Status.INVALID_ARGUMENT.withDescription(e.getMessage());
    }

    /** {@code Money} rejects more than 4 decimals; unhandled, the client would get
     * INTERNAL with an internal message. */
    @GrpcExceptionHandler(ArithmeticException.class)
    public Status statusFromArithmeticException(ArithmeticException e) {
        return Status.INVALID_ARGUMENT.withDescription("invalid amount: " + e.getMessage());
    }

    @GrpcExceptionHandler(ReservationNotMatchedException.class)
    public Status statusFromReservationNotMatchedException(ReservationNotMatchedException e) {
        return Status.NOT_FOUND.withDescription(e.getMessage());
    }

    @GrpcExceptionHandler(TransferIdempotencyConflictException.class)
    public Status statusFromTransferIdempotencyConflictException(TransferIdempotencyConflictException e) {
        return Status.ALREADY_EXISTS.withDescription(e.getMessage());
    }
}
