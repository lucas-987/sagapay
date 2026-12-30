package dev.treyer.sagapay.buildrules.naming;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The words one module's names are judged against, as the contract checks read them too.
 * @param outboundPortVerbs verbs open to the methods of an outbound port, and to nothing else
 * @param staticFactories names a static factory may carry, a trailing {@code *} marking a prefix
 * @param selfConversions names a method may carry to convert its own object
 * @param eventParticiples what happened to a business term, which may precede it in a type name
 * @param meterMechanisms technical mechanisms whose name may start a meter's, in place of a term
 */
public record Vocabulary(
        List<String> terms,
        List<String> commandVerbs,
        List<String> readingVerbs,
        List<String> predicateVerbs,
        List<String> refusingVerbs,
        List<String> outboundPortVerbs,
        List<String> staticFactories,
        List<String> selfConversions,
        List<String> eventParticiples,
        List<String> meterMechanisms) {

    private static final String FILE_NAME = "naming-vocabulary.yaml";
    private static final String TERMS = "terms";

    public static Vocabulary read(Path commonModule, Path serviceModule) {
        Vocabulary shared = readShared(commonModule);
        VocabularyFile service = VocabularyFile.open(serviceModule);
        List<String> terms = Stream.concat(service.words(TERMS, Casing.PASCAL).stream(), shared.terms.stream())
                .toList();
        return new Vocabulary(
                terms,
                service.wordsOrNone("commandVerbs", Casing.CAMEL),
                shared.readingVerbs,
                shared.predicateVerbs,
                shared.refusingVerbs,
                shared.outboundPortVerbs,
                shared.staticFactories,
                shared.selfConversions,
                shared.eventParticiples,
                shared.meterMechanisms);
    }

    /** For the shared module itself, which owns no command. */
    public static Vocabulary readShared(Path commonModule) {
        VocabularyFile common = VocabularyFile.open(commonModule);
        return new Vocabulary(
                common.words(TERMS, Casing.PASCAL),
                List.of(),
                common.words("readingVerbs", Casing.CAMEL),
                common.words("predicateVerbs", Casing.CAMEL),
                common.words("refusingVerbs", Casing.CAMEL),
                common.words("outboundPortVerbs", Casing.CAMEL),
                common.words("staticFactories", Casing.CAMEL_OR_PREFIX),
                common.words("selfConversions", Casing.CAMEL),
                common.words("eventParticiples", Casing.PASCAL),
                common.wordsOrNone("meterMechanisms", Casing.LOWER));
    }

    private enum Casing {
        PASCAL("([A-Z][a-z]+)+", "PascalCase"),
        CAMEL("[a-z][A-Za-z]*", "camelCase"),
        LOWER("[a-z]+", "lowercase"),
        CAMEL_OR_PREFIX("[a-z][A-Za-z]*\\*?", "camelCase");

        private final Pattern shape;
        private final String label;

        Casing(String shape, String label) {
            this.shape = Pattern.compile(shape);
            this.label = label;
        }
    }

    private record VocabularyFile(Path path, Map<?, ?> content) {

        static VocabularyFile open(Path module) {
            Path path = module.resolve(FILE_NAME);
            Object document;
            try {
                document = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(path));
            } catch (IOException e) {
                throw new IllegalStateException(path + " cannot be read", e);
            } catch (YAMLException e) {
                throw new IllegalStateException(path + " is not a YAML mapping", e);
            }
            if (document instanceof Map<?, ?> content) {
                return new VocabularyFile(path, content);
            }
            throw new IllegalStateException(path + " is not a YAML mapping");
        }

        List<String> words(String key, Casing casing) {
            List<String> words = wordsOrNone(key, casing);
            if (words.isEmpty()) {
                throw malformed(key, casing);
            }
            return words;
        }

        List<String> wordsOrNone(String key, Casing casing) {
            if (content.get(key) instanceof List<?> entries
                    && entries.stream()
                            .allMatch(entry -> entry instanceof String word
                                    && casing.shape.matcher(word).matches())) {
                return entries.stream().map(String.class::cast).toList();
            }
            throw malformed(key, casing);
        }

        private IllegalStateException malformed(String key, Casing casing) {
            return new IllegalStateException(
                    path + " must hold \"" + key + ": [...]\", a list of " + casing.label + " words");
        }
    }
}
