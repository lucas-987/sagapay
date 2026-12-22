package dev.treyer.sagapay.buildrules.naming;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VocabularyTest {

    private static final Map<String, String> SHARED = Map.of(
            "terms", "[Money]",
            "readingVerbs", "[get]",
            "predicateVerbs", "[is]",
            "refusingVerbs", "[require]",
            "outboundPortVerbs", "[save]",
            "staticFactories", "[newInstance, 'from*']",
            "selfConversions", "[toString]",
            "eventParticiples", "[Posted]",
            "meterMechanisms", "[outbox]");

    @TempDir
    Path root;

    private Path common;
    private Path service;

    @BeforeEach
    void modules() throws IOException {
        common = Files.createDirectory(root.resolve("common"));
        service = Files.createDirectory(root.resolve("ledger"));
    }

    private static void write(Path module, String content) throws IOException {
        Files.writeString(module.resolve("naming-vocabulary.yaml"), content);
    }

    private static String yaml(Map<String, String> entries) {
        return entries.entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue())
                .collect(Collectors.joining("\n"));
    }

    @Test
    void aServiceAddsItsTermsAndVerbsToTheSharedWords() throws IOException {
        write(common, yaml(SHARED));
        write(service, "terms: [Account]\ncommandVerbs: [post]\n");

        assertThat(Vocabulary.read(common, service))
                .isEqualTo(new Vocabulary(
                        List.of("Account", "Money"),
                        List.of("post"),
                        List.of("get"),
                        List.of("is"),
                        List.of("require"),
                        List.of("save"),
                        List.of("newInstance", "from*"),
                        List.of("toString"),
                        List.of("Posted"),
                        List.of("outbox")));
    }

    @Test
    void theSharedModuleHasNoCommandVerb() throws IOException {
        write(common, yaml(SHARED));

        assertThat(Vocabulary.readShared(common))
                .isEqualTo(new Vocabulary(
                        List.of("Money"),
                        List.of(),
                        List.of("get"),
                        List.of("is"),
                        List.of("require"),
                        List.of("save"),
                        List.of("newInstance", "from*"),
                        List.of("toString"),
                        List.of("Posted"),
                        List.of("outbox")));
    }

    @Test
    void aServiceThatOnlyReadsListsNoCommandVerb() throws IOException {
        write(common, yaml(SHARED));
        write(service, "terms: [Account]\ncommandVerbs: []\n");

        assertThat(Vocabulary.read(common, service).commandVerbs()).isEmpty();
    }

    @Test
    void refusesAServiceWithoutAFile() throws IOException {
        write(common, yaml(SHARED));

        assertThatThrownBy(() -> Vocabulary.read(common, service))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(service.resolve("naming-vocabulary.yaml") + " cannot be read");
    }

    @Test
    void refusesASharedModuleWithoutAFile() {
        assertThatThrownBy(() -> Vocabulary.readShared(common))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(common.resolve("naming-vocabulary.yaml") + " cannot be read");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            not YAML              | terms: [Account
            a list, not a mapping | '- Account'
            an empty file         | ''
            """)
    void refusesAFileThatIsNoMapping(String file, String content) throws IOException {
        write(common, yaml(SHARED));
        write(service, content);

        assertThatThrownBy(() -> Vocabulary.read(common, service))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(service.resolve("naming-vocabulary.yaml") + " is not a YAML mapping");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            no terms            | 'commandVerbs: [post]'                  | terms        | PascalCase
            no term             | 'terms: []'                             | terms        | PascalCase
            a term not listed   | 'terms: Account'                        | terms        | PascalCase
            a term in camelCase | 'terms: [account]'                      | terms        | PascalCase
            a term not a word   | 'terms: [12]'                           | terms        | PascalCase
            no command verbs    | 'terms: [Account]'                      | commandVerbs | camelCase
            a capitalised verb  | '{terms: [Account], commandVerbs: [Post]}' | commandVerbs | camelCase
            """)
    void refusesAMalformedList(String mistake, String content, String key, String casing) throws IOException {
        write(common, yaml(SHARED));
        write(service, content);

        assertThatThrownBy(() -> Vocabulary.read(common, service))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(service.resolve("naming-vocabulary.yaml") + " must hold \"" + key + ": [...]\", a list of "
                        + casing + " words");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            no shared term          | terms           | []          | PascalCase
            no reading verb         | readingVerbs    | []          | camelCase
            no predicate verb       | predicateVerbs  | []          | camelCase
            no refusing verb        | refusingVerbs   | []          | camelCase
            no outbound port verb   | outboundPortVerbs | []        | camelCase
            no static factory       | staticFactories | []          | camelCase
            a star inside a factory | staticFactories | ['fr*om']   | camelCase
            no self-conversion      | selfConversions | []          | camelCase
            no participle           | eventParticiples | []         | PascalCase
            no meter mechanism      | meterMechanisms | []          | lowercase
            a capital in a mechanism | meterMechanisms | [outBox]   | lowercase
            """)
    void refusesAMalformedSharedList(String mistake, String key, String value, String casing) throws IOException {
        Map<String, String> entries = new HashMap<>(SHARED);
        entries.put(key, value);
        write(common, yaml(entries));

        assertThatThrownBy(() -> Vocabulary.readShared(common))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(common.resolve("naming-vocabulary.yaml") + " must hold \"" + key + ": [...]\", a list of "
                        + casing + " words");
    }
}
