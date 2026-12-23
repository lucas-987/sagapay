package dev.treyer.sagapay.buildrules.naming;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** The patterns a type's name follows, by package and by what the type is. */
final class TypeNames {

    private static final String EXCEPTION = "Exception";
    private static final String PORT = "Port";
    private static final String SPRING_DATA_REPOSITORY = "org.springframework.data.repository.Repository";
    private static final String JPA_REPOSITORY = "org.springframework.data.jpa.repository.JpaRepository";
    // Spring's word for a REST endpoint is the usual one; gRPC has none of its own.
    private static final Map<String, String> REQUEST_ADAPTER_SUFFIXES = Map.of(
            "org.springframework.web.bind.annotation.RestController", "Controller",
            "org.springframework.grpc.server.service.GrpcService", "GrpcAdapter");
    private static final String SCHEDULED = "org.springframework.scheduling.annotation.Scheduled";
    private static final String KAFKA_LISTENER = "org.springframework.kafka.annotation.KafkaListener";
    private static final String STARTUP_RUNNER = "org.springframework.boot.CommandLineRunner";
    private static final String STARTUP_APPLICATION_RUNNER = "org.springframework.boot.ApplicationRunner";
    private static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";
    private static final String CONFIGURATION_PROPERTIES =
            "org.springframework.boot.context.properties.ConfigurationProperties";

    private final Vocabulary vocabulary;

    private final ServiceClients clients;

    TypeNames(Vocabulary vocabulary, ServiceClients clients) {
        this.vocabulary = vocabulary;
        this.clients = clients;
    }

    /** A nested type is read with its enclosing one, so the patterns judge top-level types only. */
    List<String> breaches(JavaClass type, Layer layer) {
        List<String> breaches = new ArrayList<>(Blacklist.breaches(type.getSimpleName(), layer));
        if (type.getEnclosingClass().isPresent()) {
            return breaches;
        }
        if (layer.isCore() && type.isAssignableTo(Throwable.class)) {
            exceptionBreach(type, layer).ifPresent(breaches::add);
        } else if (layer.isDomain() && !startsWithATerm(type.getSimpleName())) {
            breaches.add("starts with no business term");
        } else if (layer.isInboundPort() && type.isInterface()) {
            breaches.addAll(inboundPortBreaches(type));
        } else if (layer.isOutboundPort() && isOutboundPort(type)) {
            outboundPortBreach(type).ifPresent(breaches::add);
        }
        if (!type.isInterface()
                && interfacesOf(type, ".application.port.in")
                        .anyMatch(port -> port.getEnclosingClass().isEmpty())
                && !type.getSimpleName().endsWith("Service")) {
            breaches.add("is not named <Subject>Service");
        }
        breaches.addAll(inboundAdapterBreaches(type, layer));
        breaches.addAll(outboundAdapterBreaches(type, layer));
        breaches.addAll(configurationBreaches(type));
        return breaches;
    }

    private Optional<String> exceptionBreach(JavaClass exception, Layer layer) {
        String name = exception.getSimpleName();
        Set<String> services = layer.isOutboundPort() ? clients.servicesThrowing(exception) : Set.of();
        boolean follows = termStarting(name, termsAnd(services))
                .filter(term -> name.endsWith(EXCEPTION) && name.length() > term.length() + EXCEPTION.length())
                .isPresent();
        return follows ? Optional.empty() : Optional.of("is not named <Term><Condition>Exception");
    }

    /** An event participle may say what happened to the term, as in {@code BlockedTransfer}. */
    private boolean startsWithATerm(String name) {
        return termStarting(name).isPresent()
                || vocabulary.eventParticiples().stream()
                        .anyMatch(participle -> name.startsWith(participle)
                                && termStarting(name.substring(participle.length()))
                                        .isPresent());
    }

    private List<String> termsAnd(Set<String> services) {
        return Stream.concat(vocabulary.terms().stream(), services.stream()).toList();
    }

    private Optional<String> termStarting(String name) {
        return termStarting(name, vocabulary.terms());
    }

    /** The longest term, or its plural, that the name starts with as whole words. */
    private static Optional<String> termStarting(String name, List<String> terms) {
        return terms.stream()
                .flatMap(term -> Stream.of(term, pluralOf(term)))
                .filter(term ->
                        name.equals(term) || name.startsWith(term) && Character.isUpperCase(name.charAt(term.length())))
                .max(Comparator.comparingInt(String::length));
    }

    static String pluralOf(String term) {
        return term.matches(".*[^aeiou]y") ? term.substring(0, term.length() - 1) + "ies" : term + "s";
    }

    private List<String> inboundPortBreaches(JavaClass type) {
        Optional<InboundPortName> named = InboundPortName.fromTypeName(type.getSimpleName());
        if (named.isEmpty()) {
            return List.of("is neither a ...UseCase nor a ...Query");
        }
        boolean query = named.get().query();
        String action = named.get().action();
        String verb = Words.split(action).getFirst();
        List<String> breaches = new ArrayList<>();
        List<String> verbs = query ? vocabulary.readingVerbs() : vocabulary.commandVerbs();
        if (!verbs.contains(decapitalize(verb))) {
            breaches.add(query ? "starts with no reading verb" : "starts with no command verb of its service");
        }
        if (!actsOnATerm(action.substring(verb.length()))) {
            breaches.add("acts on no business term");
        }
        if (!declaresOneOperation(type)) {
            breaches.add("does not declare exactly one method");
        }
        return breaches;
    }

    private Optional<String> outboundPortBreach(JavaClass port) {
        String name = port.getSimpleName();
        if (name.endsWith(PORT)) {
            String stem = name.substring(0, name.length() - PORT.length());
            List<String> terms = termsAnd(clients.servicesImplementing(port));
            if (namesASubjectAndItsRole(stem, terms)
                    || namesItsSealedDataAndARole(port, stem)
                    || offersOneOperation(port) && namesAnOperation(stem)) {
                return Optional.empty();
            }
        }
        return Optional.of("is not named <Subject><Role>Port, nor <Verb><Subject>Port with a single operation");
    }

    /** A business term belongs to the subject, so only a word past the leading terms is a role. */
    private static boolean namesASubjectAndItsRole(String stem, List<String> terms) {
        String role = withoutLeadingTerms(stem, terms);
        return !role.isEmpty() && !role.equals(stem);
    }

    /** The data a port carries may be its subject, as in {@code OutgoingTransferEventPublishingPort}. */
    private static boolean namesItsSealedDataAndARole(JavaClass port, String stem) {
        return port.getMethods().stream()
                .flatMap(method -> method.getRawParameterTypes().stream())
                .filter(type -> type.getPackageName().equals(port.getPackageName())
                        && type.isInterface()
                        && !isOutboundPort(type))
                .map(JavaClass::getSimpleName)
                .anyMatch(data -> stem.startsWith(data)
                        && stem.length() > data.length()
                        && Character.isUpperCase(stem.charAt(data.length())));
    }

    private static String withoutLeadingTerms(String name, List<String> terms) {
        return termStarting(name, terms)
                .map(term -> withoutLeadingTerms(name.substring(term.length()), terms))
                .orElse(name);
    }

    private boolean namesAnOperation(String stem) {
        return Stream.concat(vocabulary.commandVerbs().stream(), vocabulary.readingVerbs().stream())
                .map(TypeNames::capitalize)
                .anyMatch(verb -> stem.startsWith(verb)
                        && termStarting(stem.substring(verb.length())).isPresent());
    }

    private static boolean declaresOneOperation(JavaClass port) {
        return port.getMethods().stream().filter(TypeNames::isAbstract).count() == 1;
    }

    // An inherited operation is offered too, and one declared again is still a single one.
    private static boolean offersOneOperation(JavaClass port) {
        return port.getAllMethods().stream()
                        .filter(TypeNames::isAbstract)
                        .map(method -> List.of(method.getName(), method.getRawParameterTypes()))
                        .distinct()
                        .count()
                == 1;
    }

    private static boolean isAbstract(JavaMethod method) {
        return method.getModifiers().contains(JavaModifier.ABSTRACT);
    }

    private boolean actsOnATerm(String object) {
        List<String> words = Words.split(object);
        for (int start = 0; start < words.size(); start++) {
            if (termStarting(String.join("", words.subList(start, words.size())))
                    .isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> inboundAdapterBreaches(JavaClass type, Layer layer) {
        List<String> breaches = new ArrayList<>();
        String name = type.getSimpleName();
        REQUEST_ADAPTER_SUFFIXES.forEach((annotation, suffix) -> {
            if (!type.isAnnotatedWith(annotation)) {
                return;
            }
            if (!layer.isInbound()) {
                breaches.add("serves requests outside adapter.in.<channel>");
            } else if (!name.endsWith(suffix)) {
                breaches.add("is not named <Subject>" + suffix);
            }
        });
        // The outbox relay calls no use case, so its job stands beside the table it reads.
        if (hasMethodAnnotatedWith(type, SCHEDULED)
                && !isNamedInChannel(name, layer, "Job", "scheduler")
                && !(layer.isOutbox() && name.endsWith("Job"))) {
            breaches.add("is not a <Subject><Action>Job of adapter.in.scheduler or adapter.out.outbox");
        }
        if (hasMethodAnnotatedWith(type, KAFKA_LISTENER) && !isNamedInChannel(name, layer, "Listener", "kafka")) {
            breaches.add("is not a <Subject>Listener of adapter.in.kafka");
        }
        // Only the runner that seeds is the seeder: the types it reads its input with sit beside it.
        if (layer.isSeed() && isStartupRunner(type) && !name.endsWith("Seeder")) {
            breaches.add("is not named <Subject>Seeder");
        }
        return breaches;
    }

    private static List<String> outboundAdapterBreaches(JavaClass type, Layer layer) {
        boolean implementsOutboundPort = !type.isInterface()
                && interfacesOf(type, ".application.port.out").anyMatch(TypeNames::isOutboundPort);
        boolean springData = isSpringDataRepository(type);
        if (!implementsOutboundPort && !springData) {
            return List.of();
        }
        if (!layer.isOutboundAdapter()) {
            String kind = springData ? "is a Spring Data repository" : "implements an outbound port";
            return List.of(kind + " outside adapter.out.<role>.<technology>");
        }
        // A Spring Data JPA interface is named after what it extends, not after the database.
        String technology = type.isAssignableTo(JPA_REPOSITORY) ? "Jpa" : capitalize(layer.technology());
        String suffix = springData ? technology + "Repository" : capitalize(layer.technology()) + "Adapter";
        return type.getSimpleName().endsWith(suffix) ? List.of() : List.of("is not named <Subject>" + suffix);
    }

    private static Stream<JavaClass> interfacesOf(JavaClass type, String portPackage) {
        return type.getAllRawInterfaces().stream()
                .filter(port -> port.getPackageName().endsWith(portPackage));
    }

    static boolean isSpringDataRepository(JavaClass type) {
        return type.isAssignableTo(SPRING_DATA_REPOSITORY);
    }

    // No adapter can implement a sealed outbound interface: it is the data a port carries.
    static boolean isOutboundPort(JavaClass type) {
        return type.isInterface() && !type.reflect().isSealed();
    }

    private static boolean isStartupRunner(JavaClass type) {
        return type.isAssignableTo(STARTUP_RUNNER) || type.isAssignableTo(STARTUP_APPLICATION_RUNNER);
    }

    private static boolean hasMethodAnnotatedWith(JavaClass type, String annotation) {
        return type.getMethods().stream().anyMatch(method -> method.isAnnotatedWith(annotation));
    }

    private static boolean isNamedInChannel(String name, Layer layer, String suffix, String channel) {
        return layer.isInbound() && layer.channel().equals(channel) && name.endsWith(suffix);
    }

    private static List<String> configurationBreaches(JavaClass type) {
        List<String> breaches = new ArrayList<>();
        if (type.isAnnotatedWith(CONFIGURATION) && !type.getSimpleName().endsWith("Config")) {
            breaches.add("is not named <Subject>Config");
        }
        if (type.isAnnotatedWith(CONFIGURATION_PROPERTIES)
                && !type.getSimpleName().endsWith("Properties")) {
            breaches.add("is not named <Subject>Properties");
        }
        return breaches;
    }

    static String capitalize(String word) {
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    static String decapitalize(String word) {
        return Character.toLowerCase(word.charAt(0)) + word.substring(1);
    }
}
