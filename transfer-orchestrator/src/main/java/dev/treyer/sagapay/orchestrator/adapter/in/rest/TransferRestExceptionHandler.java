package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.orchestrator.application.LogFields;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferNotFoundException;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferPageSizeOutOfBoundsException;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationCodeInvalidException;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationExpiredException;
import dev.treyer.sagapay.orchestrator.domain.TransferAmountNotPositiveException;
import dev.treyer.sagapay.orchestrator.domain.TransferIdempotencyKeyReusedException;
import dev.treyer.sagapay.orchestrator.domain.TransferNotBlockedException;
import io.opentelemetry.semconv.HttpAttributes;
import io.opentelemetry.semconv.UrlAttributes;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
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

/** The parent class answers the errors Spring detects itself, a missing header or an unreadable body
 * for instance: without it the catch-all below would turn them into a 500. */
@RestControllerAdvice(basePackageClasses = TransferController.class)
public class TransferRestExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(TransferRestExceptionHandler.class);

    private static final String UNEXPECTED_ERROR_DETAIL = "unexpected error";

    /** The same answer as the security chain gives a call without a valid token: no body. */
    @ExceptionHandler(UnidentifiedCallerException.class)
    public ResponseEntity<Void> problemFromUnidentifiedCallerException(UnidentifiedCallerException e) {
        log.warn("request refused, caller not identified", kv(LogFields.REASON, e.getMessage()));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .build();
    }

    @ExceptionHandler(TransferNotFoundException.class)
    public ProblemDetail problemFromTransferNotFoundException(TransferNotFoundException e) {
        return ApiProblemDetail.newInstance(HttpStatus.NOT_FOUND, AppErrorCode.TRANSFER_NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(TransferNotBlockedException.class)
    public ProblemDetail problemFromTransferNotBlockedException(TransferNotBlockedException e) {
        return ApiProblemDetail.newInstance(HttpStatus.CONFLICT, AppErrorCode.TRANSFER_NOT_BLOCKED, e.getMessage());
    }

    @ExceptionHandler(ConfirmationExpiredException.class)
    public ProblemDetail problemFromConfirmationExpiredException(ConfirmationExpiredException e) {
        return ApiProblemDetail.newInstance(HttpStatus.GONE, AppErrorCode.VERIFICATION_EXPIRED, e.getMessage());
    }

    @ExceptionHandler(ConfirmationCodeInvalidException.class)
    public ProblemDetail problemFromConfirmationCodeInvalidException(ConfirmationCodeInvalidException e) {
        return ApiProblemDetail.newInstance(
                HttpStatus.UNPROCESSABLE_ENTITY, AppErrorCode.INVALID_VERIFICATION_CODE, e.getMessage());
    }

    @ExceptionHandler(TransferIdempotencyKeyReusedException.class)
    public ProblemDetail problemFromTransferIdempotencyKeyReusedException(TransferIdempotencyKeyReusedException e) {
        return ApiProblemDetail.newInstance(
                HttpStatus.UNPROCESSABLE_ENTITY, AppErrorCode.IDEMPOTENCY_KEY_REUSED, e.getMessage());
    }

    @ExceptionHandler(TransferAmountNotPositiveException.class)
    public ProblemDetail problemFromTransferAmountNotPositiveException(TransferAmountNotPositiveException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    @ExceptionHandler(MalformedRequestException.class)
    public ProblemDetail problemFromMalformedRequestException(MalformedRequestException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    @ExceptionHandler(TransferPageSizeOutOfBoundsException.class)
    public ProblemDetail problemFromTransferPageSizeOutOfBoundsException(TransferPageSizeOutOfBoundsException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    /** The bounds the contract declares on a parameter, applied by the generated interface. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail problemFromConstraintViolationException(ConstraintViolationException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.MALFORMED_REQUEST, e.getMessage());
    }

    @ExceptionHandler(InvalidCursorException.class)
    public ProblemDetail problemFromInvalidCursorException(InvalidCursorException e) {
        return ApiProblemDetail.newInstance(HttpStatus.BAD_REQUEST, AppErrorCode.INVALID_CURSOR, e.getMessage());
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
