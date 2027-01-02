package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TransferContractTest {

    private static final String TRANSFER_DOCUMENT = "/openapi/transfer-service.openapi.yaml";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parameterSchema(String path, String method, String name) throws IOException {
        try (InputStream document = TransferContractTest.class.getResourceAsStream(TRANSFER_DOCUMENT)) {
            Map<String, Object> contract = new Yaml().load(document);
            Map<String, Object> paths = (Map<String, Object>) contract.get("paths");
            Map<String, Object> operation = (Map<String, Object>) ((Map<String, Object>) paths.get(path)).get(method);
            List<Map<String, Object>> parameters = (List<Map<String, Object>>) operation.get("parameters");
            return parameters.stream()
                    .filter(parameter -> name.equals(parameter.get("name")))
                    .map(parameter -> (Map<String, Object>) parameter.get("schema"))
                    .findFirst()
                    .orElseThrow();
        }
    }

    @Test
    @DisplayName("The transfers list bounds its limit as the use case does")
    void theTransfersListBoundsItsLimitAsTheUseCase() throws IOException {
        assertThat(parameterSchema("/v1/transfers", "get", "limit"))
                .containsEntry("minimum", 1)
                .containsEntry("maximum", ListTransfersQuery.LIST_TRANSFERS_MAX_LIMIT);
    }

    private static final String ACTIVITY_STREAM_DOCUMENT = "/openapi/activity-stream.openapi.yaml";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> contract(String document) throws IOException {
        try (InputStream stream = TransferContractTest.class.getResourceAsStream(document)) {
            return (Map<String, Object>) new Yaml().load(stream);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {TRANSFER_DOCUMENT, ACTIVITY_STREAM_DOCUMENT})
    @DisplayName("The contract declares every error as a problem of the fixed shape")
    void theContractFollowsTheProblemRules(String document) throws IOException {
        assertThat(ProblemContractRules.listViolations(contract(document))).isEqualTo(List.of());
    }

    @Test
    @DisplayName("The codes the two contracts declare are the codes the orchestrator answers")
    void theDeclaredCodesAreTheOrchestratorsCodes() throws IOException {
        Set<String> declared = new TreeSet<>(ProblemContractRules.listDeclaredCodes(contract(TRANSFER_DOCUMENT)));
        declared.addAll(ProblemContractRules.listDeclaredCodes(contract(ACTIVITY_STREAM_DOCUMENT)));

        assertThat(declared)
                .isEqualTo(Stream.concat(
                                Arrays.stream(AppErrorCode.values())
                                        // Answered to calls no operation receives, so no contract declares them.
                                        .filter(code -> code != AppErrorCode.RESOURCE_NOT_FOUND)
                                        .filter(code -> code != AppErrorCode.METHOD_NOT_ALLOWED)
                                        .map(AppErrorCode::name),
                                // Answered by the gateway on the service's behalf, so the service has no such code.
                                Stream.of("SERVICE_UNAVAILABLE", "TOO_MANY_REQUESTS"))
                        .collect(Collectors.toCollection(TreeSet::new)));
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("Every operation declares the 503 the gateway answers while its breaker is open")
    void everyOperationDeclaresTheGatewaysUnavailable() throws IOException {
        Map<String, Object> contract = contract(TRANSFER_DOCUMENT);
        Map<String, Object> declared = new TreeMap<>();
        ((Map<String, Map<String, Object>>) contract.get("paths"))
                .forEach((path, item) -> item.forEach((method, operation) -> {
                    if (!"parameters".equals(method)) {
                        Map<String, Object> responses =
                                (Map<String, Object>) ((Map<String, Object>) operation).get("responses");
                        declared.put(method + " " + path, responses.get("503"));
                    }
                }));
        Map<String, Object> unavailable = Map.of("$ref", "#/components/responses/ServiceUnavailable");

        assertThat(declared)
                .isEqualTo(Map.of(
                        "post /v1/transfers", unavailable,
                        "get /v1/transfers", unavailable,
                        "get /v1/transfers/{id}", unavailable,
                        "post /v1/transfers/{id}:confirm", unavailable));
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("The gateway's 503 is a problem document with its code and the delay before a retry")
    void theGatewaysUnavailableCarriesItsCodeAndRetryAfter() throws IOException {
        Map<String, Object> components = (Map<String, Object>) (contract(TRANSFER_DOCUMENT)).get("components");
        Map<String, Object> response = new HashMap<>(
                (Map<String, Object>) ((Map<String, Object>) components.get("responses")).get("ServiceUnavailable"));
        response.remove("description");

        assertThat(response).isEqualTo(new Yaml().load("""
                headers:
                  Retry-After:
                    schema: {type: integer}
                content:
                  application/problem+json:
                    schema:
                      allOf:
                        - {$ref: '#/components/schemas/Problem'}
                        - properties:
                            status: {const: 503}
                            code: {enum: [SERVICE_UNAVAILABLE]}
                """));
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName(
            "Every operation declares the 429 the gateway answers to an address or a user that sends too many requests")
    void everyOperationDeclaresTheGatewaysTooManyRequests() throws IOException {
        Map<String, Object> declared = new TreeMap<>();
        for (String document : List.of(TRANSFER_DOCUMENT, ACTIVITY_STREAM_DOCUMENT)) {
            ((Map<String, Map<String, Object>>) contract(document).get("paths"))
                    .forEach((path, item) -> item.forEach((method, operation) -> {
                        if (!"parameters".equals(method)) {
                            Map<String, Object> responses =
                                    (Map<String, Object>) ((Map<String, Object>) operation).get("responses");
                            declared.put(method + " " + path, responses.get("429"));
                        }
                    }));
        }
        Map<String, Object> tooMany = Map.of("$ref", "#/components/responses/TooManyRequests");

        assertThat(declared)
                .isEqualTo(Map.of(
                        "post /v1/transfers", tooMany,
                        "get /v1/transfers", tooMany,
                        "get /v1/transfers/{id}", tooMany,
                        "post /v1/transfers/{id}:confirm", tooMany,
                        "get /v1/activity:stream", tooMany));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {TRANSFER_DOCUMENT, ACTIVITY_STREAM_DOCUMENT})
    @SuppressWarnings("unchecked")
    @DisplayName("The gateway's 429 is a problem document with its code and the delay before a retry")
    void theGatewaysTooManyRequestsCarriesItsCodeAndRetryAfter(String document) throws IOException {
        Map<String, Object> components = (Map<String, Object>) (contract(document)).get("components");
        Map<String, Object> response = new HashMap<>(
                (Map<String, Object>) ((Map<String, Object>) components.get("responses")).get("TooManyRequests"));
        response.remove("description");

        assertThat(response).isEqualTo(new Yaml().load("""
                headers:
                  Retry-After:
                    schema: {type: integer}
                content:
                  application/problem+json:
                    schema:
                      allOf:
                        - {$ref: '#/components/schemas/Problem'}
                        - properties:
                            status: {const: 429}
                            code: {enum: [TOO_MANY_REQUESTS]}
                """));
    }

    /** The smallest contract the rules accept: one secured operation with its 401 and its default. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> minimalContract() {
        return (Map<String, Object>) new Yaml().load("""
                security: [{oidc: []}]
                paths:
                  /v1/things:
                    get:
                      responses:
                        '200': {description: ok}
                        '401': {description: unauthenticated}
                        default: {$ref: '#/components/responses/InternalError'}
                components:
                  responses:
                    InternalError:
                      description: unexpected failure
                      content:
                        application/problem+json:
                          schema:
                            allOf:
                              - {$ref: '#/components/schemas/Problem'}
                              - properties: {status: {const: 500}, code: {enum: [INTERNAL_ERROR]}}
                  schemas:
                    Problem:
                      type: object
                      description: any text
                      required: [title, status, code]
                      additionalProperties: false
                      properties:
                        type: {type: string}
                        title: {type: string}
                        status: {type: integer}
                        detail: {type: string}
                        instance: {type: string}
                        code: {type: string}
                """);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> node(Map<String, Object> parent, String... keys) {
        Map<String, Object> node = parent;
        for (String key : keys) {
            node = (Map<String, Object>) node.get(key);
        }
        return node;
    }

    private static Map<String, Object> thingsResponses(Map<String, Object> contract) {
        return node(contract, "paths", "/v1/things", "get", "responses");
    }

    @Test
    @DisplayName("The minimal contract breaks no rule")
    void theMinimalContractBreaksNoRule() {
        assertThat(ProblemContractRules.listViolations(minimalContract())).isEqualTo(List.of());
    }

    @Test
    @DisplayName("A Problem schema with another property breaks the fixed shape")
    void aProblemWithAnotherPropertyIsRefused() {
        Map<String, Object> contract = minimalContract();
        node(contract, "components", "schemas", "Problem", "properties").put("trace", Map.of("type", "string"));

        assertThat(ProblemContractRules.listViolations(contract))
                .isEqualTo(List.of("Problem differs from the fixed shape"));
    }

    @Test
    @DisplayName("An error response in another media type is refused")
    void anErrorResponseInAnotherMediaTypeIsRefused() {
        Map<String, Object> contract = minimalContract();
        thingsResponses(contract)
                .put("404", Map.of("description", "missing", "content", Map.of("application/json", Map.of())));

        assertThat(ProblemContractRules.listViolations(contract))
                .isEqualTo(List.of("GET /v1/things 404 is not application/problem+json alone"));
    }

    @Test
    @DisplayName("An error response whose code is not narrowed is refused")
    void anErrorResponseWithoutItsCodesIsRefused() {
        Map<String, Object> contract = minimalContract();
        thingsResponses(contract)
                .put(
                        "404",
                        Map.of(
                                "description",
                                "missing",
                                "content",
                                Map.of(
                                        "application/problem+json",
                                        Map.of("schema", Map.of("$ref", "#/components/schemas/Problem")))));

        assertThat(ProblemContractRules.listViolations(contract))
                .isEqualTo(List.of("GET /v1/things 404 does not narrow code to an enum of Problem"));
    }

    @Test
    @DisplayName("A secured operation without a 401 is refused")
    void aSecuredOperationWithoutUnauthenticatedIsRefused() {
        Map<String, Object> contract = minimalContract();
        thingsResponses(contract).remove("401");

        assertThat(ProblemContractRules.listViolations(contract))
                .isEqualTo(List.of("GET /v1/things is secured but declares no 401"));
    }

    @Test
    @DisplayName("A 401 with a body is refused")
    void anUnauthenticatedWithABodyIsRefused() {
        Map<String, Object> contract = minimalContract();
        thingsResponses(contract)
                .put(
                        "401",
                        Map.of(
                                "description",
                                "unauthenticated",
                                "content",
                                Map.of(
                                        "application/problem+json",
                                        Map.of("schema", Map.of("$ref", "#/components/schemas/Problem")))));

        assertThat(ProblemContractRules.listViolations(contract)).isEqualTo(List.of("GET /v1/things 401 has a body"));
    }

    @Test
    @DisplayName("A public operation needs no 401")
    void aPublicOperationNeedsNoUnauthenticated() {
        Map<String, Object> contract = minimalContract();
        thingsResponses(contract).remove("401");
        node(contract, "paths", "/v1/things", "get").put("security", List.of());

        assertThat(ProblemContractRules.listViolations(contract)).isEqualTo(List.of());
    }

    @Test
    @DisplayName("An operation without a default response is refused")
    void anOperationWithoutDefaultIsRefused() {
        Map<String, Object> contract = minimalContract();
        thingsResponses(contract).remove("default");

        assertThat(ProblemContractRules.listViolations(contract))
                .isEqualTo(List.of("GET /v1/things declares no default response"));
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("A default response that does not fix the status at 500 is refused")
    void aDefaultResponseWithoutItsStatusIsRefused() {
        Map<String, Object> contract = minimalContract();
        List<Map<String, Object>> parts = (List<Map<String, Object>>) node(
                        contract,
                        "components",
                        "responses",
                        "InternalError",
                        "content",
                        "application/problem+json",
                        "schema")
                .get("allOf");
        node(parts.get(1), "properties").remove("status");

        assertThat(ProblemContractRules.listViolations(contract))
                .isEqualTo(List.of("GET /v1/things default is not the general 500 INTERNAL_ERROR"));
    }
}
