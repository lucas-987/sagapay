package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.regex.Pattern;

/**
 * Answers the calls of the API that no controller receives, which an advice bound to the
 * controllers' package never sees. Left to Spring they are forwarded to {@code /error}, which the
 * security chain refuses. Outside the API they are left to Spring.
 */
@RestControllerAdvice
public class UnroutedRequestExceptionHandler {

    private static final Pattern API_PATH = Pattern.compile("/v1(/.*)?");

    private static final String UNKNOWN_PATH_DETAIL = "no resource at this path";

    private static final String METHOD_NOT_ALLOWED_DETAIL = "this path does not answer this method";

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> problemFromNoResourceFoundException(
            NoResourceFoundException e, HttpServletRequest request) throws NoResourceFoundException {
        if (!isOfTheApi(request)) {
            throw e;
        }
        return answer(HttpStatus.NOT_FOUND, AppErrorCode.RESOURCE_NOT_FOUND, UNKNOWN_PATH_DETAIL, e.getHeaders());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> problemFromHttpRequestMethodNotSupportedException(
            HttpRequestMethodNotSupportedException e, HttpServletRequest request)
            throws HttpRequestMethodNotSupportedException {
        if (!isOfTheApi(request)) {
            throw e;
        }
        return answer(
                HttpStatus.METHOD_NOT_ALLOWED,
                AppErrorCode.METHOD_NOT_ALLOWED,
                METHOD_NOT_ALLOWED_DETAIL,
                e.getHeaders());
    }

    private static boolean isOfTheApi(HttpServletRequest request) {
        return API_PATH.matcher(request.getRequestURI()).matches();
    }

    private static ResponseEntity<ProblemDetail> answer(
            HttpStatus status, AppErrorCode code, String detail, HttpHeaders headers) {
        return ResponseEntity.status(status).headers(headers).body(ApiProblemDetail.newInstance(status, code, detail));
    }
}
