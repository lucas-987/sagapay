package dev.treyer.sagapay.ledger.adapter.in.rest;

import dev.treyer.sagapay.ledger.application.port.in.AccountIdsOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.application.port.in.HandleUnknownException;
import dev.treyer.sagapay.ledger.application.port.in.PostingPageSizeOutOfBoundsException;
import io.opentelemetry.semconv.HttpAttributes;
import io.opentelemetry.semconv.UrlAttributes;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import static net.logstash.logback.argument.StructuredArguments.kv;

/** The parent class answers the errors Spring detects itself, a missing or unreadable parameter for
 * instance: without it the catch-all below would turn them into a 500. */
@RestControllerAdvice(basePackageClasses = LedgerController.class)
public class LedgerRestExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(LedgerRestExceptionHandler.class);

    private static final String ACCOUNT_IDS_PARAMETER = "ids";

    private static final String UNEXPECTED_ERROR_DETAIL = "unexpected error";

    @ExceptionHandler(AccountNotFoundException.class)
    public ProblemDetail problemFromAccountNotFoundException(AccountNotFoundException e) {
        return ApiProblemDetail.newInstance(HttpStatus.NOT_FOUND, AppErrorCode.ACCOUNT_NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(InvalidCursorException.class)
    public ProblemDetail problemFromInvalidCursorException(InvalidCursorException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_CURSOR, e.getMessage());
    }

    @ExceptionHandler(InvalidAccountIdsException.class)
    public ProblemDetail problemFromInvalidAccountIdsException(InvalidAccountIdsException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_ACCOUNT_IDS, e.getMessage());
    }

    @ExceptionHandler(AccountIdsOutOfBoundsException.class)
    public ProblemDetail problemFromAccountIdsOutOfBoundsException(AccountIdsOutOfBoundsException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_ACCOUNT_IDS, e.getMessage());
    }

    @ExceptionHandler(PostingPageSizeOutOfBoundsException.class)
    public ProblemDetail problemFromPostingPageSizeOutOfBoundsException(PostingPageSizeOutOfBoundsException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    /** The bounds the contract declares on a parameter, applied by the generated interface. A count of
     * ids out of bounds answers as the use case's own refusal does, so the answer does not depend on
     * which of the two saw it first. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail problemFromConstraintViolationException(ConstraintViolationException e) {
        if (e.getConstraintViolations().stream().anyMatch(LedgerRestExceptionHandler::isOnAccountIds)) {
            return problemFromAccountIdsOutOfBoundsException(new AccountIdsOutOfBoundsException());
        }
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    private static boolean isOnAccountIds(ConstraintViolation<?> violation) {
        String parameter = null;
        for (Path.Node node : violation.getPropertyPath()) {
            parameter = node.getName();
        }
        return ACCOUNT_IDS_PARAMETER.equals(parameter);
    }

    @ExceptionHandler(HandleUnknownException.class)
    public ProblemDetail problemFromHandleUnknownException(HandleUnknownException e) {
        return ApiProblemDetail.newInstance(HttpStatus.NOT_FOUND, AppErrorCode.RECIPIENT_NOT_FOUND, e.getMessage());
    }

    /** The message stays in the log: it may name internals the caller has no use for. */
    @ExceptionHandler(Exception.class)
    public ProblemDetail problemFromUnexpectedException(Exception e, HttpServletRequest request) {
        log.error(
                "request failed unexpectedly",
                kv(HttpAttributes.HTTP_REQUEST_METHOD.getKey(), request.getMethod()),
                kv(UrlAttributes.URL_PATH.getKey(), request.getRequestURI()),
                e);
        return ApiProblemDetail.newInstance(
                HttpStatus.INTERNAL_SERVER_ERROR, AppErrorCode.INTERNAL_ERROR, UNEXPECTED_ERROR_DETAIL);
    }

    // Spring answers the errors it detects itself with a status of its choosing. A 400 is a request
    // it could not read, malformed in this API; any other status is one no operation declares, so it
    // is answered like an unexpected failure. Spring MVC hands an exception handler a
    // ServletWebRequest.
    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (statusCode.value() == HttpStatus.BAD_REQUEST.value()) {
            return super.handleExceptionInternal(ex, body, headers, statusCode, request);
        }
        ProblemDetail problem = problemFromUnexpectedException(ex, ((ServletWebRequest) request).getRequest());
        return super.handleExceptionInternal(ex, problem, headers, HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    // Only Spring's own 400 problem reaches here without a code of this API.
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        Object apiBody = body instanceof ApiProblemDetail
                ? body
                : ApiProblemDetail.fromProblemDetail((ProblemDetail) body, AppErrorCode.MALFORMED_REQUEST);
        return super.createResponseEntity(apiBody, headers, statusCode, request);
    }
}
