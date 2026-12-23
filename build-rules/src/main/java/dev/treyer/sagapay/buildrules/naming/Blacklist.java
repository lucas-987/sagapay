package dev.treyer.sagapay.buildrules.naming;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The words refused wherever a rule here applies them. The vague verbs and nouns are refused by the
 * PMD rule set, which needs no knowledge of the architecture.
 */
final class Blacklist {

    // A sweep is, in banking, an automatic transfer of funds between accounts.
    private static final Set<String> EVERYWHERE = Set.of("sweep", "sweeper");

    // The domain and the application are free of technology, names included.
    private static final Set<String> TECHNOLOGY = Set.of(
            "jdbc",
            "jpa",
            "sql",
            "postgres",
            "redis",
            "kafka",
            "rabbit",
            "amqp",
            "grpc",
            "rest",
            "http",
            "json",
            "avro",
            "proto",
            "spring",
            "micrometer",
            "sse",
            "dto",
            "entity",
            "impl");

    private Blacklist() {}

    static List<String> breaches(String name, Layer layer) {
        List<String> breaches = new ArrayList<>();
        for (String word : Words.split(name)) {
            String lowered = word.toLowerCase(Locale.ROOT);
            if (EVERYWHERE.contains(lowered)) {
                breaches.add("holds the blacklisted word " + word);
            } else if (layer.isCore() && TECHNOLOGY.contains(lowered)) {
                breaches.add("holds the technology word " + word);
            }
        }
        return breaches;
    }
}
