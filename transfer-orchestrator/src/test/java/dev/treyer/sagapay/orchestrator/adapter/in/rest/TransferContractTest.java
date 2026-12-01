package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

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
                .containsEntry("maximum", ListTransfersUseCase.LIST_TRANSFERS_MAX_LIMIT);
    }
}
