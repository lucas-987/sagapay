package dev.treyer.sagapay.ledger.adapter.in.rest;

import dev.treyer.sagapay.common.error.AppErrorCode;
import dev.treyer.sagapay.common.error.Problems;
import dev.treyer.sagapay.ledger.application.port.in.AccountIdsOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.LimitOutOfBoundsException;
import dev.treyer.sagapay.ledger.domain.CurrencyMismatchException;
import dev.treyer.sagapay.ledger.domain.IdempotencyConflictException;
import dev.treyer.sagapay.ledger.domain.InvalidAmountException;
import dev.treyer.sagapay.ledger.domain.NoMatchingReservationException;
import dev.treyer.sagapay.ledger.domain.UnknownHandleException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(basePackageClasses = LedgerRestAdapter.class)
public class LedgerRestExceptionHandler {

    private static final String ACCOUNT_IDS_PARAMETER = "ids";

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleUnknownAccount(IllegalArgumentException e) {
        return Problems.of(HttpStatus.NOT_FOUND, AppErrorCode.ACCOUNT_NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(CurrencyMismatchException.class)
    public ProblemDetail handleCurrencyMismatch(CurrencyMismatchException e) {
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.CURRENCY_MISMATCH, e.getMessage());
    }

    /** Unreachable from the current REST endpoints; mirrors the gRPC advice. */
    @ExceptionHandler(InvalidAmountException.class)
    public ProblemDetail handleInvalidAmount(InvalidAmountException e) {
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_AMOUNT, e.getMessage());
    }

    @ExceptionHandler(NoMatchingReservationException.class)
    public ProblemDetail handleNoMatchingReservation(NoMatchingReservationException e) {
        return Problems.of(HttpStatus.NOT_FOUND, AppErrorCode.RESERVATION_NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ProblemDetail handleIdempotencyConflict(IdempotencyConflictException e) {
        return Problems.of(HttpStatus.CONFLICT, AppErrorCode.DUPLICATE_OPERATION, e.getMessage());
    }

    @ExceptionHandler(InvalidCursorException.class)
    public ProblemDetail handleInvalidCursor(InvalidCursorException e) {
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_CURSOR, e.getMessage());
    }

    @ExceptionHandler(InvalidAccountIdsException.class)
    public ProblemDetail handleInvalidAccountIds(InvalidAccountIdsException e) {
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_ACCOUNT_IDS, e.getMessage());
    }

    @ExceptionHandler(AccountIdsOutOfBoundsException.class)
    public ProblemDetail handleAccountIdsOutOfBounds(AccountIdsOutOfBoundsException e) {
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_ACCOUNT_IDS, e.getMessage());
    }

    @ExceptionHandler(LimitOutOfBoundsException.class)
    public ProblemDetail handleLimitOutOfBounds(LimitOutOfBoundsException e) {
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    /** The bounds the contract declares on a parameter, applied by the generated interface. A count of
     * ids out of bounds answers as the use case's own refusal does, so the answer does not depend on
     * which of the two saw it first. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException e) {
        if (e.getConstraintViolations().stream().anyMatch(LedgerRestExceptionHandler::isOnAccountIds)) {
            return handleAccountIdsOutOfBounds(new AccountIdsOutOfBoundsException());
        }
        return Problems.of(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    private static boolean isOnAccountIds(ConstraintViolation<?> violation) {
        String parameter = null;
        for (Path.Node node : violation.getPropertyPath()) {
            parameter = node.getName();
        }
        return ACCOUNT_IDS_PARAMETER.equals(parameter);
    }

    @ExceptionHandler(UnknownHandleException.class)
    public ProblemDetail handleUnknownHandle(UnknownHandleException e) {
        return Problems.of(HttpStatus.NOT_FOUND, AppErrorCode.RECIPIENT_NOT_FOUND, e.getMessage());
    }
}
