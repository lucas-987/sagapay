package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The rules every error of a REST contract follows, read from the parsed document: one problem
 * shape, every error response a problem whose code is narrowed to the codes its status carries,
 * a 401 without a body on every secured operation, and a general 500 as the default response. The
 * 401 is the exception: its cause is in the challenge of its {@code WWW-Authenticate} header.
 */
final class ProblemContractRules {

    static final String PROBLEM_MEDIA_TYPE = "application/problem+json";

    static final Map<String, Object> PROBLEM_SCHEMA = Map.of(
            "type",
            "object",
            "required",
            List.of("title", "status", "code"),
            "additionalProperties",
            false,
            "properties",
            Map.of(
                    "type", Map.of("type", "string"),
                    "title", Map.of("type", "string"),
                    "status", Map.of("type", "integer"),
                    "detail", Map.of("type", "string"),
                    "instance", Map.of("type", "string"),
                    "code", Map.of("type", "string")));

    private static final String PROBLEM_REFERENCE = "#/components/schemas/Problem";
    private static final String RESPONSES_REFERENCE_PREFIX = "#/components/responses/";
    private static final String REFERENCE = "$ref";
    private static final String DEFAULT_RESPONSE = "default";
    private static final String UNAUTHENTICATED_STATUS = "401";
    private static final int FIRST_ERROR_STATUS = 400;
    private static final int INTERNAL_ERROR_STATUS = 500;
    private static final Set<String> HTTP_METHODS = Set.of("get", "put", "post", "delete", "patch", "head", "options");

    private ProblemContractRules() {}

    static List<String> listViolations(Map<String, Object> contract) {
        List<String> violations = new ArrayList<>();
        Map<String, Object> problem = new HashMap<>(map(map(map(contract, "components"), "schemas"), "Problem"));
        problem.remove("description");
        if (!PROBLEM_SCHEMA.equals(problem)) {
            violations.add("Problem differs from the fixed shape");
        }
        map(contract, "paths")
                .forEach((path, item) -> map(item).forEach((method, operation) -> {
                    if (HTTP_METHODS.contains(method)) {
                        listOperationViolations(
                                contract, method.toUpperCase() + " " + path, map(operation), violations);
                    }
                }));
        return violations;
    }

    /** Every code an error response of the contract declares, whatever its operation and status. */
    static Set<String> listDeclaredCodes(Map<String, Object> contract) {
        Set<String> codes = new TreeSet<>();
        map(contract, "paths")
                .values()
                .forEach(item -> map(item).forEach((method, operation) -> {
                    if (HTTP_METHODS.contains(method)) {
                        map(map(operation), "responses").forEach((status, response) -> {
                            if (isError(status)) {
                                codes.addAll(findCodes(resolve(contract, map(response))));
                            }
                        });
                    }
                }));
        return codes;
    }

    private static void listOperationViolations(
            Map<String, Object> contract,
            String operationName,
            Map<String, Object> operation,
            List<String> violations) {
        Map<String, Object> responses = map(operation, "responses");
        responses.forEach((status, response) -> {
            String responseName = operationName + " " + status;
            if (UNAUTHENTICATED_STATUS.equals(status)) {
                if (resolve(contract, map(response)).containsKey("content")) {
                    violations.add(responseName + " has a body");
                }
            } else if (isError(status)) {
                listErrorResponseViolations(responseName, resolve(contract, map(response)), violations);
            }
        });
        if (isSecured(contract, operation) && !responses.containsKey(UNAUTHENTICATED_STATUS)) {
            violations.add(operationName + " is secured but declares no 401");
        }
        if (!responses.containsKey(DEFAULT_RESPONSE)) {
            violations.add(operationName + " declares no default response");
        } else if (!isGeneralInternalError(resolve(contract, map(responses.get(DEFAULT_RESPONSE))))) {
            violations.add(operationName + " default is not the general 500 INTERNAL_ERROR");
        }
    }

    private static void listErrorResponseViolations(
            String responseName, Map<String, Object> response, List<String> violations) {
        Map<String, Object> content = map(response, "content");
        if (!content.keySet().equals(Set.of(PROBLEM_MEDIA_TYPE))) {
            violations.add(responseName + " is not " + PROBLEM_MEDIA_TYPE + " alone");
            return;
        }
        if (findCodes(response).isEmpty()) {
            violations.add(responseName + " does not narrow code to an enum of Problem");
        }
    }

    /** The codes of a problem response written as {@code allOf} of Problem and a narrowed code, else none. */
    private static List<String> findCodes(Map<String, Object> response) {
        Map<String, Object> schema = map(map(map(response, "content"), PROBLEM_MEDIA_TYPE), "schema");
        if (!(schema.get("allOf") instanceof List<?> parts) || parts.size() != 2) {
            return List.of();
        }
        if (!PROBLEM_REFERENCE.equals(map(parts.get(0)).get(REFERENCE))) {
            return List.of();
        }
        Object codes = map(map(map(parts.get(1)), "properties"), "code").get("enum");
        if (!(codes instanceof List<?> values) || values.isEmpty()) {
            return List.of();
        }
        return values.stream().map(String::valueOf).toList();
    }

    private static boolean isGeneralInternalError(Map<String, Object> response) {
        if (!findCodes(response).equals(List.of(AppErrorCode.INTERNAL_ERROR.name()))) {
            return false;
        }
        List<?> parts = (List<?>)
                map(map(map(response, "content"), PROBLEM_MEDIA_TYPE), "schema").get("allOf");
        Object status = map(map(map(parts.get(1)), "properties"), "status").get("const");
        return Integer.valueOf(INTERNAL_ERROR_STATUS).equals(status);
    }

    private static boolean isSecured(Map<String, Object> contract, Map<String, Object> operation) {
        Object security = operation.containsKey("security") ? operation.get("security") : contract.get("security");
        return security instanceof List<?> requirements
                && requirements.stream()
                        .anyMatch(requirement -> !map(requirement).isEmpty());
    }

    private static boolean isError(String status) {
        return DEFAULT_RESPONSE.equals(status) || Integer.parseInt(status) >= FIRST_ERROR_STATUS;
    }

    private static Map<String, Object> resolve(Map<String, Object> contract, Map<String, Object> response) {
        Object reference = response.get(REFERENCE);
        if (reference instanceof String name && name.startsWith(RESPONSES_REFERENCE_PREFIX)) {
            return map(
                    map(map(contract, "components"), "responses"), name.substring(RESPONSES_REFERENCE_PREFIX.length()));
        }
        return response;
    }

    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        return map(parent.get(key));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object node) {
        return node instanceof Map<?, ?> value ? (Map<String, Object>) value : Map.of();
    }
}
