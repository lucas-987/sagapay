package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.LevelResolverFactory;
import com.atlassian.oai.validator.report.ValidationReport;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultMatcher;

import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks an answer of the orchestrator's REST API against the contract that declares its path, so that
 * a status, a media type or a code the contract does not declare for the operation fails the test that
 * provoked it.
 */
public final class TransferContractResponses {

    private static final List<String> DOCUMENTS =
            List.of("/openapi/transfer-service.openapi.yaml", "/openapi/activity-stream.openapi.yaml");

    private static final String PATH_MISSING = "validation.request.path.missing";

    // Each error response narrows Problem with an allOf branch that names only code. The validator
    // otherwise closes every schema it reads, that branch included, and refuses the other properties
    // of Problem; the fixed shape of Problem is held by the static test of the contracts instead.
    private static final List<OpenApiInteractionValidator> VALIDATORS = DOCUMENTS.stream()
            .map(document -> OpenApiInteractionValidator.createForSpecificationUrl(document)
                    .withLevelResolver(LevelResolverFactory.withAdditionalPropertiesIgnored())
                    .build())
            .toList();

    private TransferContractResponses() {}

    /** The keys of what the contracts refuse in this answer to this request, none when one declares it. */
    static List<String> listViolationKeys(String method, String path, int status, String contentType, String body) {
        return listErrors(method, path, status, contentType, body).stream()
                .map(ValidationReport.Message::getKey)
                .toList();
    }

    private static List<String> describeViolations(
            String method, String path, int status, String contentType, String body) {
        return listErrors(method, path, status, contentType, body).stream()
                .map(message -> message.getKey() + ": " + message.getMessage())
                .toList();
    }

    /** The errors of the contract that has the path; a path no contract has is reported by the first. */
    private static List<ValidationReport.Message> listErrors(
            String method, String path, int status, String contentType, String body) {
        SimpleResponse.Builder response = SimpleResponse.Builder.status(status).withBody(body);
        if (contentType != null) {
            response.withContentType(contentType);
        }
        SimpleResponse answer = response.build();
        List<List<ValidationReport.Message>> reports = VALIDATORS.stream()
                .map(validator ->
                        validator.validateResponse(path, Request.Method.valueOf(method), answer).getMessages().stream()
                                .filter(message -> message.getLevel() == ValidationReport.Level.ERROR)
                                .toList())
                .toList();
        return reports.stream()
                .filter(errors -> errors.stream().noneMatch(message -> PATH_MISSING.equals(message.getKey())))
                .findFirst()
                .orElse(reports.get(0));
    }

    /** Every MockMvc answer, through {@code alwaysExpect}. */
    public static ResultMatcher matchesTheContract() {
        return result -> {
            MockHttpServletRequest request = result.getRequest();
            MockHttpServletResponse response = result.getResponse();
            assertThat(describeViolations(
                            request.getMethod(),
                            request.getRequestURI(),
                            response.getStatus(),
                            response.getContentType(),
                            response.getContentAsString(StandardCharsets.UTF_8)))
                    .as("answer of %s %s against the contract", request.getMethod(), request.getRequestURI())
                    .isEmpty();
        };
    }

    /** An answer read over HTTP from the running service. */
    public static void assertMatchesTheContract(HttpResponse<String> response) {
        URI uri = response.request().uri();
        assertThat(describeViolations(
                        response.request().method(),
                        uri.getPath(),
                        response.statusCode(),
                        response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(null),
                        response.body()))
                .as("answer of %s %s against the contract", response.request().method(), uri.getPath())
                .isEmpty();
    }
}
