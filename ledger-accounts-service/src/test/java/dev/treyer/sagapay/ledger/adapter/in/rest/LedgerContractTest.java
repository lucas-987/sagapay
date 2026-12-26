package dev.treyer.sagapay.ledger.adapter.in.rest;

import dev.treyer.sagapay.ledger.application.port.in.ListPostingsQuery;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountNamesQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

/**
 * The caller's wallet is chosen by the token, so the contract must not let a request name
 * another account.
 */
class LedgerContractTest {

    private static final String LEDGER_DOCUMENT = "/openapi/ledger-accounts-service.openapi.yaml";

    @SuppressWarnings("unchecked")
    private static List<String> parameterNames(String path) throws IOException {
        try (InputStream document = LedgerContractTest.class.getResourceAsStream(LEDGER_DOCUMENT)) {
            Map<String, Object> contract = new Yaml().load(document);
            Map<String, Object> paths = (Map<String, Object>) contract.get("paths");
            Map<String, Object> get = (Map<String, Object>) ((Map<String, Object>) paths.get(path)).get("get");
            List<Map<String, Object>> parameters = (List<Map<String, Object>>) get.get("parameters");
            return parameters == null
                    ? List.of()
                    : parameters.stream().map(p -> (String) p.get("name")).toList();
        }
    }

    @Test
    @DisplayName("The wallet operation takes no parameter: the account is the token's")
    void theWalletTakesNoParameter() throws IOException {
        assertThat(parameterNames("/v1/wallet")).isEmpty();
    }

    @Test
    @DisplayName("The postings operation takes paging parameters and no account id")
    void thePostingsTakePagingParametersOnly() throws IOException {
        assertThat(parameterNames("/v1/wallet/postings")).containsExactly("from", "cursor", "limit");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> getOperation(String path) throws IOException {
        try (InputStream document = LedgerContractTest.class.getResourceAsStream(LEDGER_DOCUMENT)) {
            Map<String, Object> contract = new Yaml().load(document);
            Map<String, Object> paths = (Map<String, Object>) contract.get("paths");
            return (Map<String, Object>) ((Map<String, Object>) paths.get(path)).get("get");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> response(String path, String status) throws IOException {
        Map<String, Object> responses = (Map<String, Object>) getOperation(path).get("responses");
        return (Map<String, Object>) responses.get(status);
    }

    @SuppressWarnings("unchecked")
    private static Set<String> contentTypes(Map<String, Object> response) {
        return ((Map<String, Object>) response.get("content")).keySet();
    }

    @Test
    @DisplayName("The lookup declares its 404 as a problem document")
    void theLookupDeclaresItsNotFound() throws IOException {
        Map<String, Object> notFound = response("/v1/accounts:lookup", "404");

        assertThat(notFound).isNotNull();
        assertThat(contentTypes(notFound)).containsExactly("application/problem+json");
        assertThat(notFound.get("description")).isEqualTo("no account has this handle (code RECIPIENT_NOT_FOUND)");
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("The names read declares its 200, 400, 401, 429, 503 and default")
    void theNamesReadDeclaresItsAnswers() throws IOException {
        Map<String, Object> responses =
                (Map<String, Object>) getOperation("/v1/accounts:lookupNames").get("responses");

        assertThat(responses.keySet()).containsExactly("200", "400", "401", "429", "503", "default");
        assertThat(contentTypes(response("/v1/accounts:lookupNames", "400")))
                .containsExactly("application/problem+json");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parameterSchema(String path, String name) throws IOException {
        List<Map<String, Object>> parameters =
                (List<Map<String, Object>>) getOperation(path).get("parameters");
        return parameters.stream()
                .filter(parameter -> name.equals(parameter.get("name")))
                .map(parameter -> (Map<String, Object>) parameter.get("schema"))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("The names read bounds its ids as the use case does")
    void theNamesReadBoundsItsIdsAsTheUseCase() throws IOException {
        assertThat(parameterSchema("/v1/accounts:lookupNames", "ids"))
                .containsEntry("minItems", 1)
                .containsEntry("maxItems", LookupAccountNamesQuery.LOOKUP_ACCOUNT_NAMES_MAX_IDS);
    }

    @Test
    @DisplayName("The postings read bounds its limit as the use case does")
    void thePostingsReadBoundsItsLimitAsTheUseCase() throws IOException {
        assertThat(parameterSchema("/v1/wallet/postings", "limit"))
                .containsEntry("minimum", 1)
                .containsEntry("maximum", ListPostingsQuery.LIST_POSTINGS_MAX_LIMIT);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ledgerContract() throws IOException {
        try (InputStream document = LedgerContractTest.class.getResourceAsStream(LEDGER_DOCUMENT)) {
            return (Map<String, Object>) new Yaml().load(document);
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName(
            "Every operation declares the 429 the gateway answers to an address or a user that sends too many requests")
    void everyOperationDeclaresTheGatewaysTooManyRequests() throws IOException {
        Map<String, Object> declared = new TreeMap<>();
        ((Map<String, Map<String, Object>>) ledgerContract().get("paths"))
                .forEach((path, item) -> declared.put(
                        path,
                        ((Map<String, Object>) ((Map<String, Object>) item.get("get")).get("responses")).get("429")));
        Map<String, Object> tooMany = Map.of("$ref", "#/components/responses/TooManyRequests");

        assertThat(declared)
                .isEqualTo(Map.of(
                        "/v1/wallet", tooMany,
                        "/v1/wallet/postings", tooMany,
                        "/v1/accounts:lookup", tooMany,
                        "/v1/accounts:lookupNames", tooMany));
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("The gateway's 429 is a problem document with its code and the delay before a retry")
    void theGatewaysTooManyRequestsCarriesItsCodeAndRetryAfter() throws IOException {
        Map<String, Object> components = (Map<String, Object>) (ledgerContract()).get("components");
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

    @Test
    @DisplayName("The ledger contract declares every error as a problem of the fixed shape")
    void theLedgerContractFollowsTheProblemRules() throws IOException {
        assertThat(ProblemContractRules.listViolations(ledgerContract())).isEqualTo(List.of());
    }

    @Test
    @DisplayName("The codes the contract declares are the codes the ledger answers")
    void theDeclaredCodesAreTheLedgersCodes() throws IOException {
        assertThat(ProblemContractRules.listDeclaredCodes(ledgerContract()))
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
        Map<String, Object> contract = ledgerContract();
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
                        "get /v1/wallet", unavailable,
                        "get /v1/wallet/postings", unavailable,
                        "get /v1/accounts:lookup", unavailable,
                        "get /v1/accounts:lookupNames", unavailable));
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("The gateway's 503 is a problem document with its code and the delay before a retry")
    void theGatewaysUnavailableCarriesItsCodeAndRetryAfter() throws IOException {
        Map<String, Object> components = (Map<String, Object>) (ledgerContract()).get("components");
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
