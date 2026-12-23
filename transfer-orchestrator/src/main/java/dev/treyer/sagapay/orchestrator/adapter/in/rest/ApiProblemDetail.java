package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** A problem document (RFC 9457) with one of the orchestrator's error codes in a "code" field. */
public final class ApiProblemDetail extends ProblemDetail {

    // A property rather than a field: ProblemDetail's equality compares the properties, and
    // Spring's Jackson mix-in writes each of them as a top-level member.
    private static final String CODE_PROPERTY = "code";

    private ApiProblemDetail(HttpStatusCode status, AppErrorCode code, String detail) {
        super(status.value());
        setDetail(detail);
        setProperty(CODE_PROPERTY, code.name());
    }

    private ApiProblemDetail(ProblemDetail problem, AppErrorCode code) {
        super(problem);
        setProperty(CODE_PROPERTY, code.name());
    }

    public static ApiProblemDetail newInstance(HttpStatusCode status, AppErrorCode code, String detail) {
        return new ApiProblemDetail(status, code, detail);
    }

    /** Spring's problem for an error it detected itself, with the code it carries in this API. */
    public static ApiProblemDetail fromProblemDetail(ProblemDetail problem, AppErrorCode code) {
        return new ApiProblemDetail(problem, code);
    }
}
