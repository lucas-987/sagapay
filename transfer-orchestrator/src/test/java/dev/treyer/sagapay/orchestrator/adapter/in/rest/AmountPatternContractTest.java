package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.common.domain.Money;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The documents cannot import the rule from {@link Money}, and the two are released apart: this
 * holds them together against the version of the shared module the service is built with. Each
 * service has its own copy of this test, since each one is built alone.
 */
class AmountPatternContractTest {

    private static final String PATTERN = "^\\d+(\\.\\d+)?$";
    private static final int MAX_LENGTH = 64;
    private static final Set<String> AMOUNT_PROPERTIES = Set.of("amount", "balance", "available", "held");

    private static final List<String> ACCEPTED = List.of("0", "7", "007", "80", "80.00", "0.5", "0".repeat(MAX_LENGTH));
    private static final List<String> REFUSED = List.of(
            "",
            " ",
            "-1",
            "+1",
            "1e3",
            ".5",
            "5.",
            "1.2.3",
            "1,5",
            "1 000",
            " 1",
            "1 ",
            "1\n",
            "NaN",
            "\u0661",
            "0".repeat(MAX_LENGTH + 1));

    /** An amount of a document that is written as a text, wherever it is declared. */
    private record AmountSchema(String location, Object pattern, Object maxLength) {

        boolean accepts(String text) {
            return Pattern.compile((String) pattern).matcher(text).matches() && text.length() <= (int) maxLength;
        }
    }

    private static AmountSchema amount(String location) {
        return new AmountSchema(location, PATTERN, MAX_LENGTH);
    }

    static Stream<Arguments> documents() {
        return Stream.of(
                Arguments.of(
                        "transfer-service", new AmountSchema[] {amount("components.schemas.Money.properties.amount")}),
                Arguments.of("activity-stream", new AmountSchema[] {
                    amount("components.schemas.TransferPostedData.properties.amount"),
                    amount("components.schemas.TransferBlockedData.properties.amount"),
                    amount("components.schemas.TransferFailedData.properties.amount")
                }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    @DisplayName("Every amount of the document accepts and refuses the same texts as Money")
    void theAmountsOfTheDocumentFollowMoney(String document, AmountSchema[] expected) throws IOException {
        assertFollowsMoney(document, expected);
    }

    private static void assertFollowsMoney(String document, AmountSchema... expected) throws IOException {
        List<AmountSchema> amounts = amountSchemas(document);

        assertThat(amounts).containsExactlyInAnyOrder(expected);
        for (AmountSchema schema : amounts) {
            assertThat(ACCEPTED).allMatch(text -> schema.accepts(text) && isWrittenAmount(text));
            assertThat(REFUSED).noneMatch(text -> schema.accepts(text) || isWrittenAmount(text));
        }
    }

    private static boolean isWrittenAmount(String text) {
        try {
            Money.newInstance(text, "EUR");
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static List<AmountSchema> amountSchemas(String document) throws IOException {
        try (InputStream yaml =
                AmountPatternContractTest.class.getResourceAsStream("/openapi/" + document + ".openapi.yaml")) {
            Map<?, ?> root = new Yaml().load(yaml);
            List<AmountSchema> amounts = new ArrayList<>();
            collect(root, "", root, amounts);
            return amounts;
        }
    }

    // A property that refers to an object holds an amount with its currency, whose own text is
    // found on it.
    private static void collect(Object node, String location, Map<?, ?> root, List<AmountSchema> amounts) {
        if (node instanceof Map<?, ?> map) {
            map.forEach((key, value) -> {
                String path = location.isEmpty() ? String.valueOf(key) : location + "." + key;
                if (location.endsWith(".properties") && AMOUNT_PROPERTIES.contains(String.valueOf(key))) {
                    Map<?, ?> schema = dereference((Map<?, ?>) value, root);
                    if (!"object".equals(schema.get("type"))) {
                        amounts.add(new AmountSchema(path, schema.get("pattern"), schema.get("maxLength")));
                    }
                }
                collect(value, path, root, amounts);
            });
        } else if (node instanceof List<?> list) {
            list.forEach(item -> collect(item, location, root, amounts));
        }
    }

    private static Map<?, ?> dereference(Map<?, ?> schema, Map<?, ?> root) {
        if (!(schema.get("$ref") instanceof String reference)) {
            return schema;
        }
        Map<?, ?> target = root;
        for (String segment : reference.substring("#/".length()).split("/")) {
            target = (Map<?, ?>) target.get(segment);
        }
        return dereference(target, root);
    }
}
