package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.domain.AmountNotPositiveException;
import dev.treyer.sagapay.ledger.domain.CurrencyMismatchException;
import dev.treyer.sagapay.ledger.domain.ReservationNotMatchedException;
import dev.treyer.sagapay.ledger.domain.TransferIdempotencyConflictException;
import io.grpc.Status;
import io.grpc.StatusException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.grpc.server.advice.GrpcAdvice;
import org.springframework.grpc.server.advice.GrpcExceptionHandler;
import org.springframework.grpc.server.security.SecurityGrpcExceptionHandler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

/** Must be {@code public}: the handler methods are invoked reflectively without
 * {@code setAccessible}. */
@GrpcAdvice
public class LedgerGrpcExceptionAdvice {

    private static final SecurityGrpcExceptionHandler SECURITY_EXCEPTIONS = new SecurityGrpcExceptionHandler();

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

    /** {@code Money} rejects more than 4 decimals, a fault of the request. */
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

    // The database cannot serve the call for now (a lock or query timeout, no connection, no
    // transaction, a commit of unknown outcome): the caller is told to try again, with no
    // message. These are failures the ledger cannot act on, unlike the catch-all below.

    @GrpcExceptionHandler(TransientDataAccessException.class)
    public Status statusFromTransientDataAccessException(TransientDataAccessException e) {
        return Status.UNAVAILABLE;
    }

    @GrpcExceptionHandler(DataAccessResourceFailureException.class)
    public Status statusFromDataAccessResourceFailureException(DataAccessResourceFailureException e) {
        return Status.UNAVAILABLE;
    }

    @GrpcExceptionHandler(CannotCreateTransactionException.class)
    public Status statusFromCannotCreateTransactionException(CannotCreateTransactionException e) {
        return Status.UNAVAILABLE;
    }

    /**
     * A commit that failed may or may not have been applied. The use cases are idempotent, so
     * another attempt is safe, whereas a definitive failure could fail a transfer whose money
     * moved.
     */
    @GrpcExceptionHandler(TransactionSystemException.class)
    public Status statusFromTransactionSystemException(TransactionSystemException e) {
        return Status.UNAVAILABLE;
    }

    /**
     * {@code INTERNAL}, with no message and the cause on the status for the logging interceptor.
     * Any {@code Throwable}: an {@code Error} would end {@code UNKNOWN}, retried and unlogged.
     * Found before Spring gRPC's security handler, so it answers in that handler's place, adding
     * the cause, which the client never receives and which says why a call was refused.
     * A status exception thrown by ledger code would also need handing back; none is.
     */
    @GrpcExceptionHandler(Throwable.class)
    public Status statusFromThrowable(Throwable e) {
        StatusException refusal = SECURITY_EXCEPTIONS.handleException(e);
        if (refusal != null) {
            return refusal.getStatus().withCause(e);
        }
        return Status.INTERNAL.withCause(e);
    }
}
