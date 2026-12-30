package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The check every REST adapter test applies to its answers refuses what the contracts do not declare. */
class TransferContractResponsesTest {

    private static final String PROBLEM = "application/problem+json";

    private static final String TRANSFER = "/v1/transfers/0a1b2c3d-0000-4000-8000-0000000000d4";

    private static final String TRANSFER_DETAIL = """
            {"id": "0a1b2c3d-0000-4000-8000-0000000000d4", "senderId": "0a1b2c3d-0000-4000-8000-0000000000a1",
             "recipientId": "0a1b2c3d-0000-4000-8000-0000000000b2", "amount": {"currency": "EUR", "amount": "%s"},
             "note": "pizza", "status": "POSTED", "failureReason": null, "createdAt": "2026-11-01T10:00:00Z",
             "updatedAt": "2026-11-01T10:00:01Z", "steps": [], "confirmationDeadline": null}""";

    static Stream<Arguments> answers() {
        return Stream.of(
                Arguments.of(
                        "a declared status and code",
                        "GET",
                        TRANSFER,
                        404,
                        PROBLEM,
                        """
                        {"title": "Not Found", "status": 404, "detail": "unknown transfer",
                         "instance": "%s", "code": "TRANSFER_NOT_FOUND"}""".formatted(TRANSFER),
                        List.of()),
                Arguments.of(
                        "the detail of a transfer without failure reason or deadline",
                        "GET",
                        TRANSFER,
                        200,
                        "application/json",
                        TRANSFER_DETAIL.formatted("80.00"),
                        List.of()),
                Arguments.of(
                        "a signed amount",
                        "GET",
                        TRANSFER,
                        200,
                        "application/json",
                        TRANSFER_DETAIL.formatted("-80.00"),
                        List.of("validation.response.body.schema.pattern")),
                Arguments.of(
                        "a transfer sent without a note",
                        "POST",
                        "/v1/transfers",
                        202,
                        "application/json",
                        """
                        {"id": "0a1b2c3d-0000-4000-8000-0000000000d4", "senderId": "0a1b2c3d-0000-4000-8000-0000000000a1",
                         "recipientId": "0a1b2c3d-0000-4000-8000-0000000000b2",
                         "amount": {"currency": "EUR", "amount": "80.00"}, "note": null, "status": "INITIATED",
                         "failureReason": null, "createdAt": "2026-11-01T10:00:00Z",
                         "updatedAt": "2026-11-01T10:00:00Z"}""",
                        List.of()),
                Arguments.of(
                        "the last page of transfers, without a next cursor",
                        "GET",
                        "/v1/transfers",
                        200,
                        "application/json",
                        """
                        {"items": [], "nextCursor": null}""",
                        List.of()),
                Arguments.of(
                        "a code the status does not carry on that operation",
                        "POST",
                        TRANSFER + ":confirm",
                        409,
                        PROBLEM,
                        """
                        {"title": "Conflict", "status": 409, "code": "VERIFICATION_EXPIRED"}""",
                        List.of("validation.response.body.schema.enum")),
                Arguments.of(
                        "a status the operation does not declare",
                        "GET",
                        TRANSFER,
                        409,
                        PROBLEM,
                        """
                        {"title": "Conflict", "status": 409, "code": "INTERNAL_ERROR"}""",
                        List.of("validation.response.body.schema.const")),
                Arguments.of(
                        "an error in another media type",
                        "GET",
                        TRANSFER,
                        404,
                        "application/json",
                        """
                        {"title": "Not Found", "status": 404, "code": "TRANSFER_NOT_FOUND"}""",
                        List.of("validation.response.contentType.notAllowed")),
                Arguments.of(
                        "an error without a body",
                        "GET",
                        TRANSFER,
                        404,
                        null,
                        "",
                        List.of("validation.response.body.missing")),
                Arguments.of(
                        "the refusal of the activity stream", "GET", "/v1/activity:stream", 401, null, "", List.of()),
                Arguments.of(
                        "a refusal with a body",
                        "GET",
                        "/v1/activity:stream",
                        401,
                        PROBLEM,
                        """
                        {"title": "Unauthorized", "status": 401, "code": "UNAUTHENTICATED"}""",
                        List.of("validation.response.body.unexpected")),
                Arguments.of(
                        "a code the activity stream does not declare",
                        "GET",
                        "/v1/activity:stream",
                        500,
                        PROBLEM,
                        """
                        {"title": "Internal Server Error", "status": 500, "code": "TRANSFER_NOT_FOUND"}""",
                        List.of("validation.response.body.schema.enum")),
                Arguments.of(
                        "an open activity stream",
                        "GET",
                        "/v1/activity:stream",
                        200,
                        "text/event-stream",
                        ":open\n\n",
                        List.of()),
                Arguments.of(
                        "a path neither contract has",
                        "GET",
                        "/v1/accounts",
                        200,
                        "application/json",
                        "{}",
                        List.of("validation.request.path.missing")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("answers")
    void anAnswerIsCheckedAgainstItsOperation(
            String ignoredName,
            String method,
            String path,
            int status,
            String contentType,
            String body,
            List<String> expected) {
        assertThat(TransferContractResponses.listViolationKeys(method, path, status, contentType, body))
                .isEqualTo(expected);
    }
}
