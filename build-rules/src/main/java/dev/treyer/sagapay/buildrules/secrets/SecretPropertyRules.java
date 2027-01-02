package dev.treyer.sagapay.buildrules.secrets;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The rules of the secrets a service reads from its committed properties files, shared by the tests
 * of the services. A secret is read through a placeholder with no fallback, filled by a secret file or
 * the environment, so that no guessable credential stands in the repository. The private key of a
 * certificate may be given as the location of its file, which holds no secret: key material never
 * starts with that prefix.
 */
public final class SecretPropertyRules {

    private static final Pattern PROPERTIES_FILE = Pattern.compile("application(-[a-z0-9-]+)?\\.properties");

    private static final Pattern PLACEHOLDER_WITHOUT_DEFAULT = Pattern.compile("\\$\\{[A-Z][A-Z0-9_]*}");

    // A word boundary of a key's last segment: a dash, an underscore, or a lower-case letter followed
    // by an upper-case one, as in a camel-case Flyway placeholder.
    private static final Pattern WORD_BOUNDARY = Pattern.compile("[-_]|(?<=[a-z0-9])(?=[A-Z])");

    // Read from the environment by relaxed binding, never from a file: a placeholder with no value
    // would bind as its own text.
    private static final String SCRAPER_PREFIX = "scraper.";

    private static final String PRIVATE_KEY_SUFFIX = ".private-key";
    private static final String FILE_LOCATION_PREFIX = "file:";

    private static final Set<String> SECRET_WORDS =
            Set.of("password", "secret", "token", "credential", "credentials", "key", "code");

    private SecretPropertyRules() {}

    /**
     * The properties of the {@code application*.properties} files of the folder that break a rule:
     * a key whose last word names a secret has any value but one placeholder of an environment
     * variable with no default (the file location of a private key excepted), or a key sets the
     * scraper's credential.
     */
    public static List<String> listBreaches(Path resources) {
        List<String> breaches = new ArrayList<>();
        for (Path file : listPropertiesFiles(resources)) {
            Properties properties = read(file);
            for (String key : new TreeSet<>(properties.stringPropertyNames())) {
                String value = properties.getProperty(key).strip();
                String where = file.getFileName() + ": " + key;
                if (key.startsWith(SCRAPER_PREFIX)) {
                    breaches.add(where + " sets the scraper's credential, which only the environment sets");
                } else if (isSecret(key)
                        && !isFileOfPrivateKey(key, value)
                        && !PLACEHOLDER_WITHOUT_DEFAULT.matcher(value).matches()) {
                    breaches.add(where + " is a secret: its value must be ${ENVIRONMENT_VARIABLE} with no default");
                }
            }
        }
        return breaches;
    }

    static boolean isSecret(String key) {
        String lastSegment = key.substring(key.lastIndexOf('.') + 1);
        String[] words = WORD_BOUNDARY.split(lastSegment);
        return SECRET_WORDS.contains(words[words.length - 1].toLowerCase(Locale.ROOT));
    }

    private static boolean isFileOfPrivateKey(String key, String value) {
        return key.endsWith(PRIVATE_KEY_SUFFIX) && value.startsWith(FILE_LOCATION_PREFIX);
    }

    private static List<Path> listPropertiesFiles(Path resources) {
        try (Stream<Path> files = Files.list(resources)) {
            return files.filter(file -> PROPERTIES_FILE
                            .matcher(file.getFileName().toString())
                            .matches())
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + resources, e);
        }
    }

    private static Properties read(Path file) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
        return properties;
    }
}
