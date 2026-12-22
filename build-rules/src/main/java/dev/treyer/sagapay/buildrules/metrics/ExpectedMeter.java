package dev.treyer.sagapay.buildrules.metrics;

import java.util.Optional;
import java.util.Set;

/**
 * What a service says one of its meters is.
 * @param baseUnit the unit its values are in, none when it counts or has no unit
 * @param tags the names of the tags it may carry
 */
public record ExpectedMeter(Optional<String> baseUnit, Set<String> tags) {

    public static ExpectedMeter measuredIn(String baseUnit, String... tags) {
        return new ExpectedMeter(Optional.of(baseUnit), Set.of(tags));
    }

    public static ExpectedMeter withoutUnit(String... tags) {
        return new ExpectedMeter(Optional.empty(), Set.of(tags));
    }
}
