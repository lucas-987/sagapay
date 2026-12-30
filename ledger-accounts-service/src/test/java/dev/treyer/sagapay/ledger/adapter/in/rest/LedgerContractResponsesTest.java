package dev.treyer.sagapay.ledger.adapter.in.rest;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The check every REST adapter test applies to its answers refuses what the contract does not
 * declare. */
class LedgerContractResponsesTest {

    private static final String PROBLEM = "application/problem+json";

    static Stream<Arguments> answers() {
        return Stream.of(
                Arguments.of("a declared status and code", "/v1/wallet", 404, PROBLEM, """
                        {"title": "Not Found", "status": 404, "detail": "unknown account",
                         "instance": "/v1/wallet", "code": "ACCOUNT_NOT_FOUND"}""", List.of()),
                Arguments.of(
                        "the last page of postings, without a next cursor",
                        "/v1/wallet/postings",
                        200,
                        "application/json",
                        """
                        {"items": [], "nextCursor": null}""",
                        List.of()),
                Arguments.of(
                        "a signed amount",
                        "/v1/wallet/postings",
                        200,
                        "application/json",
                        """
                        {"items": [{"amount": {"currency": "EUR", "amount": "-1.00"}}], "nextCursor": null}""",
                        List.of("validation.response.body.schema.pattern")),
                Arguments.of(
                        "a code the status does not carry on that operation",
                        "/v1/wallet",
                        404,
                        PROBLEM,
                        """
                        {"title": "Not Found", "status": 404, "code": "RECIPIENT_NOT_FOUND"}""",
                        List.of("validation.response.body.schema.enum")),
                Arguments.of(
                        "a status the operation does not declare",
                        "/v1/wallet",
                        409,
                        PROBLEM,
                        """
                        {"title": "Conflict", "status": 409, "code": "INTERNAL_ERROR"}""",
                        List.of("validation.response.body.schema.const")),
                Arguments.of(
                        "an error in another media type",
                        "/v1/wallet",
                        404,
                        "application/json",
                        """
                        {"title": "Not Found", "status": 404, "code": "ACCOUNT_NOT_FOUND"}""",
                        List.of("validation.response.contentType.notAllowed")),
                Arguments.of(
                        "an error without a body",
                        "/v1/wallet",
                        404,
                        null,
                        "",
                        List.of("validation.response.body.missing")),
                Arguments.of("a refusal without a body", "/v1/accounts:lookupNames", 401, null, "", List.of()),
                Arguments.of(
                        "a refusal with a body",
                        "/v1/accounts:lookupNames",
                        401,
                        PROBLEM,
                        """
                        {"title": "Unauthorized", "status": 401, "code": "UNAUTHENTICATED"}""",
                        List.of("validation.response.body.unexpected")),
                Arguments.of(
                        "a path the contract does not have",
                        "/v1/accounts",
                        200,
                        "application/json",
                        "{}",
                        List.of("validation.request.path.missing")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("answers")
    void anAnswerIsCheckedAgainstItsOperation(
            String ignoredName, String path, int status, String contentType, String body, List<String> expected) {
        assertThat(LedgerContractResponses.listViolationKeys("GET", path, status, contentType, body))
                .isEqualTo(expected);
    }
}
