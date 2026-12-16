package dev.treyer.sagapay.buildrules.metrics;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import dev.treyer.sagapay.buildrules.naming.Vocabulary;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * The rules of the meters the services declare, shared by their tests. The meters of the libraries
 * are not judged: only the classes of a service are registered.
 */
public final class MeterRules {

    private static final Pattern DOTTED_WORDS = Pattern.compile("[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)*");

    // The registry of a monitoring system writes the unit of a meter itself, from its base unit.
    private static final Set<String> UNIT_WORDS = Set.of(
            "nanoseconds",
            "microseconds",
            "milliseconds",
            "ms",
            "seconds",
            "minutes",
            "hours",
            "days",
            "bytes",
            "kilobytes",
            "megabytes",
            "gigabytes",
            "percent",
            "ratio");

    private MeterRules() {}

    /**
     * The domain and the application say what happened through an outbound port: how it is counted
     * is the business of an adapter. The whole library is refused, not only its registry, since a
     * meter or an annotation of it ties the core to it just as much.
     */
    public static ArchRule coreDependsOnNoMeterLibrary(String basePackage) {
        return noClasses()
                .that()
                .resideInAnyPackage(basePackage + ".domain..", basePackage + ".application..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("io.micrometer..");
    }

    /**
     * A production class using a registry or a binder has to be given, so that no meter escapes.
     * @param declaringClasses named below the base package: they are visible to their package only
     * @param stubs stands in for each dependency of a declaring class other than the registry
     */
    public static List<String> listBreaches(
            String basePackage,
            Vocabulary vocabulary,
            Map<String, ExpectedMeter> expected,
            List<String> declaringClasses,
            Function<Class<?>, Object> stubs) {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages(basePackage);
        return listBreaches(production, basePackage, vocabulary, expected, declaringClasses, stubs);
    }

    static List<String> listBreaches(
            JavaClasses production,
            String basePackage,
            Vocabulary vocabulary,
            Map<String, ExpectedMeter> expected,
            List<String> declaringClasses,
            Function<Class<?>, Object> stubs) {
        MeterRegistry registry = new SimpleMeterRegistry();
        // A meter created on first use would never be judged: each class has to declare when built.
        List<String> silent = new ArrayList<>();
        for (String name : declaringClasses) {
            int declaredBefore = registry.getMeters().size();
            register(basePackage + "." + name, registry, stubs);
            if (registry.getMeters().size() == declaredBefore) {
                silent.add(name + ": declares no meter when built");
            }
        }
        Stream<String> unregistered = production.stream()
                .filter(MeterRules::isUsingMeters)
                .map(type -> type.getName().substring(basePackage.length() + 1))
                .filter(name -> !declaringClasses.contains(name))
                .sorted()
                .map(name -> name + ": uses a meter registry or binder and is not registered");
        return Stream.of(unregistered, silent.stream(), listRegistryBreaches(registry, vocabulary, expected).stream())
                .flatMap(Function.identity())
                .toList();
    }

    static List<String> listRegistryBreaches(
            MeterRegistry registry, Vocabulary vocabulary, Map<String, ExpectedMeter> expected) {
        // A meter has one series per combination of tag values: its name is judged once.
        Map<String, List<Meter.Id>> declared = registry.getMeters().stream()
                .map(Meter::getId)
                .collect(Collectors.groupingBy(Meter.Id::getName, TreeMap::new, Collectors.toList()));
        Set<String> names = new TreeSet<>(declared.keySet());
        names.addAll(expected.keySet());
        return names.stream()
                .flatMap(name -> breachesOf(name, declared.getOrDefault(name, List.of()), vocabulary, expected)
                        .map(breach -> name + ": " + breach))
                .toList();
    }

    private static Stream<String> breachesOf(
            String name, List<Meter.Id> series, Vocabulary vocabulary, Map<String, ExpectedMeter> expected) {
        if (series.isEmpty()) {
            return Stream.of("is expected but no registered class declares it");
        }
        List<String> breaches = new ArrayList<>();
        List<String> words = Arrays.asList(name.split("\\."));
        if (!DOTTED_WORDS.matcher(name).matches()) {
            breaches.add("is not lowercase words separated by dots");
        }
        if (!isStartingWithATermOrAMechanism(words.getFirst(), vocabulary)) {
            breaches.add("starts with neither a business term nor a listed mechanism");
        }
        String baseUnit = series.getFirst().getBaseUnit();
        words.stream()
                .filter(word -> UNIT_WORDS.contains(word) || word.equals(baseUnit))
                .forEach(word -> breaches.add("writes the unit " + word + " in its name"));
        ExpectedMeter meter = expected.get(name);
        if (meter == null) {
            breaches.add("is not in the table of expected meters");
            return breaches.stream();
        }
        String expectedUnit = meter.baseUnit().orElse(null);
        series.forEach(id -> {
            if (!Objects.equals(id.getBaseUnit(), expectedUnit)) {
                breaches.add("has the base unit " + Objects.toString(id.getBaseUnit(), "none") + ", expected "
                        + meter.baseUnit().orElse("none"));
            }
            id.getTags().stream().map(Tag::getKey).forEach(tag -> {
                if (!meter.tags().contains(tag)) {
                    breaches.add("has the tag " + tag + ", which its table entry does not allow");
                }
                if (!DOTTED_WORDS.matcher(tag).matches()) {
                    breaches.add("has the tag " + tag + ", which is not lowercase words separated by dots");
                }
            });
        });
        return breaches.stream().distinct();
    }

    private static boolean isStartingWithATermOrAMechanism(String word, Vocabulary vocabulary) {
        return vocabulary.meterMechanisms().contains(word)
                || vocabulary.terms().stream().anyMatch(word::equalsIgnoreCase);
    }

    // A binder is caught too: its interface or superclass is one of its direct dependencies.
    private static boolean isUsingMeters(JavaClass type) {
        return type.getDirectDependenciesFromSelf().stream()
                .map(Dependency::getTargetClass)
                .anyMatch(target ->
                        target.isAssignableTo(MeterRegistry.class) || target.isAssignableTo(MeterBinder.class));
    }

    private static void register(String className, MeterRegistry registry, Function<Class<?>, Object> stubs) {
        try {
            Constructor<?>[] constructors = Class.forName(className).getDeclaredConstructors();
            if (constructors.length != 1) {
                throw new IllegalStateException(
                        className + " cannot be registered: it does not have exactly one constructor");
            }
            Constructor<?> constructor = constructors[0];
            constructor.setAccessible(true);
            Object declaring = constructor.newInstance(Arrays.stream(constructor.getParameterTypes())
                    .map(type -> MeterRegistry.class.isAssignableFrom(type) ? registry : stubs.apply(type))
                    .toArray());
            if (declaring instanceof MeterBinder binder) {
                binder.bindTo(registry);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(className + " cannot be registered", e);
        }
    }
}
