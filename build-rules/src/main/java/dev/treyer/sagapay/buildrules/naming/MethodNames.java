package dev.treyer.sagapay.buildrules.naming;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** What the name of a method promises about what it does and returns. */
final class MethodNames {

    // What Spring Data derives a query from, and the hint of a row lock.
    private static final Pattern DERIVED_QUERY_OR_LOCK =
            Pattern.compile("^(find|get|read|query|count|exists|list)By[A-Z].*|.*ForUpdate$");

    // The contract a generated type comes from, as the conversions write it.
    private static final List<String> CONTRACTS = List.of("Proto", "Rest");

    private static final String UNEXPECTED_EXCEPTION = "UnexpectedException";

    private final Vocabulary vocabulary;

    private final ServiceClients clients;

    MethodNames(Vocabulary vocabulary, ServiceClients clients) {
        this.vocabulary = vocabulary;
        this.clients = clients;
    }

    List<String> breaches(JavaMethod method, Layer layer) {
        if (isNamedByTheCompilerOrBySupertype(method) || isComponentOfSealedData(method, layer)) {
            return List.of();
        }
        List<String> breaches = new ArrayList<>(Blacklist.breaches(method.getName(), layer));
        List<String> words = Words.split(method.getName());
        breaches.addAll(predicateBreaches(method, words));
        breaches.addAll(queryBreaches(method, words.getFirst()));
        if (layer.isOutboundPort()
                && DERIVED_QUERY_OR_LOCK.matcher(method.getName()).matches()) {
            breaches.add("names a derived query or a lock");
        }
        if (layer.isInboundPort()) {
            inboundPortBreach(method).ifPresent(breaches::add);
        }
        if (isStaticFactory(method) || isSelfConversion(method)) {
            return breaches;
        }
        if (isConversion(method, words, layer)) {
            conversionBreach(method, words).ifPresent(breaches::add);
        } else if (createsItsOwnType(method) && !hasFactoryName(method)) {
            breaches.add("creates its own type without a factory name");
        } else if (layer.isCore() && !method.getModifiers().contains(JavaModifier.PRIVATE)) {
            if (isCalledOnAnotherService(method, layer)) {
                rpcBreach(method).ifPresent(breaches::add);
            } else {
                verbBreach(method, words, layer).ifPresent(breaches::add);
            }
        }
        return breaches;
    }

    private static boolean isNamedByTheCompilerOrBySupertype(JavaMethod method) {
        JavaClass owner = method.getOwner();
        if (method.getModifiers().contains(JavaModifier.SYNTHETIC)) {
            return true;
        }
        boolean parameterless = method.getRawParameterTypes().isEmpty();
        if (owner.isRecord()
                && parameterless
                && owner.tryGetField(method.getName()).isPresent()) {
            return true;
        }
        boolean isStatic = method.getModifiers().contains(JavaModifier.STATIC);
        if (owner.isEnum()
                && isStatic
                && (method.getName().equals("values") || method.getName().equals("valueOf"))) {
            return true;
        }
        return !isStatic && !method.getModifiers().contains(JavaModifier.PRIVATE) && isOverride(method);
    }

    // A record keeps its component names, and so does the sealed type that declares them for all.
    private static boolean isComponentOfSealedData(JavaMethod method, Layer layer) {
        if (!(layer.isDomain() || layer.isOutboundPort())
                || !method.getModifiers().contains(JavaModifier.ABSTRACT)
                || !method.getRawParameterTypes().isEmpty()) {
            return false;
        }
        Class<?> owner = method.getOwner().reflect();
        return owner.isSealed() && isHeldByEveryRecordOf(owner, method.getName());
    }

    private static boolean isHeldByEveryRecordOf(Class<?> type, String component) {
        if (type.isSealed()) {
            return Arrays.stream(type.getPermittedSubclasses())
                    .allMatch(permitted -> isHeldByEveryRecordOf(permitted, component));
        }
        return isRecordWith(type, component);
    }

    private static boolean isRecordWith(Class<?> type, String component) {
        return type.isRecord()
                && Arrays.stream(type.getRecordComponents())
                        .anyMatch(held -> held.getName().equals(component));
    }

    private static boolean isOverride(JavaMethod method) {
        JavaClass owner = method.getOwner();
        return isBridged(method)
                || Stream.concat(owner.getAllRawSuperclasses().stream(), owner.getAllRawInterfaces().stream())
                        .flatMap(supertype -> supertype.getMethods().stream())
                        .anyMatch(inherited ->
                                hasSignatureOf(method, inherited.getName(), inherited.getRawParameterTypes()));
    }

    // A method of a generic supertype has other parameter types than the one it implements: the
    // compiler adds a bridge that calls it, and only it, not its overloads.
    private static boolean isBridged(JavaMethod method) {
        return method.getOwner().getMethods().stream()
                .filter(other -> other.getModifiers().contains(JavaModifier.BRIDGE)
                        && other.getName().equals(method.getName()))
                .flatMap(bridge -> bridge.getMethodCallsFromSelf().stream())
                .anyMatch(call ->
                        hasSignatureOf(method, call.getName(), call.getTarget().getRawParameterTypes()));
    }

    private static boolean hasSignatureOf(JavaMethod method, String name, List<JavaClass> parameterTypes) {
        return method.getName().equals(name)
                && names(method.getRawParameterTypes()).equals(names(parameterTypes));
    }

    private static List<String> names(List<JavaClass> types) {
        return types.stream().map(JavaClass::getName).toList();
    }

    private List<String> predicateBreaches(JavaMethod method, List<String> words) {
        String returned = method.getRawReturnType().getName();
        boolean isBoolean = returned.equals("boolean") || returned.equals(Boolean.class.getName());
        boolean promisesBoolean = vocabulary.predicateVerbs().contains(words.getFirst());
        if (isBoolean && !promisesBoolean) {
            return List.of("returns boolean without a predicate verb");
        }
        if (!isBoolean && promisesBoolean) {
            return List.of("starts with a predicate verb without returning boolean");
        }
        return List.of();
    }

    private static List<String> queryBreaches(JavaMethod method, String verb) {
        JavaClass returned = method.getRawReturnType();
        boolean optional = returned.isEquivalentTo(Optional.class);
        if (verb.equals("find") && !optional) {
            return List.of("finds without returning an Optional");
        }
        if (verb.equals("get") && optional) {
            return List.of("gets an Optional, which is what a find returns");
        }
        boolean several = returned.isAssignableTo(Iterable.class)
                || returned.isAssignableTo(Stream.class)
                || returned.isArray()
                || returned.getSimpleName().endsWith("Page");
        if (verb.equals("list") && !several) {
            return List.of("lists without returning a collection or a page");
        }
        return List.of();
    }

    private static Optional<String> inboundPortBreach(JavaMethod method) {
        return InboundPortName.fromTypeName(method.getOwner().getSimpleName())
                .filter(port -> method.getOwner().getMethods().size() == 1)
                .map(InboundPortName::methodName)
                .filter(expected -> !method.getName().equals(expected))
                .map(expected -> "is not named like its interface, " + expected);
    }

    // In the core, what a factory takes decides whether it also has to start with a verb.
    private boolean isStaticFactory(JavaMethod method) {
        JavaClass owner = method.getOwner();
        return createsItsOwnType(method)
                && hasFactoryName(method)
                && method.getParameterTypes().stream()
                        .flatMap(type -> type.getAllInvolvedRawTypes().stream())
                        .allMatch(involved -> isOfJava(involved) || involved.equals(owner));
    }

    private static boolean createsItsOwnType(JavaMethod method) {
        return method.getModifiers().contains(JavaModifier.STATIC)
                && method.getRawReturnType().equals(method.getOwner());
    }

    private boolean hasFactoryName(JavaMethod method) {
        return vocabulary.staticFactories().stream().anyMatch(factory -> matches(factory, method.getName()));
    }

    private static boolean matches(String factory, String name) {
        if (!factory.endsWith("*")) {
            return name.equals(factory);
        }
        String prefix = factory.substring(0, factory.length() - 1);
        return name.equals(prefix) || name.startsWith(prefix) && Character.isUpperCase(name.charAt(prefix.length()));
    }

    private static boolean isOfJava(JavaClass type) {
        return type.isPrimitive() || type.getPackageName().startsWith("java.");
    }

    private boolean isSelfConversion(JavaMethod method) {
        return !method.getModifiers().contains(JavaModifier.STATIC)
                && method.getRawParameterTypes().isEmpty()
                && !method.getRawReturnType().getName().equals("void")
                && vocabulary.selfConversions().contains(method.getName());
    }

    private static boolean isConversion(JavaMethod method, List<String> words, Layer layer) {
        String first = words.getFirst();
        // Only an adapter writes <target>From<Source>, for a generated target. In the core, a name
        // with From further on is an action and still starts with a verb.
        boolean namesAGeneratedTarget =
                !layer.isCore() && !method.getRawParameterTypes().isEmpty() && words.contains("From");
        return first.equals("to") || first.equals("from") || namesAGeneratedTarget;
    }

    /**
     * The source is the simple name of a parameter's type, since the call does not show it. A name
     * the source shares with the target is told apart by its contract, {@code moneyFromProtoMoney},
     * and {@code Exception} alone is what no other handler expected.
     */
    private static Optional<String> conversionBreach(JavaMethod method, List<String> words) {
        if (words.getFirst().equals("to")) {
            return Optional.of("converts without naming its source");
        }
        int from = words.getFirst().equals("from") ? 0 : words.indexOf("From");
        String source = String.join("", words.subList(from + 1, words.size()));
        boolean named = method.getParameterTypes().stream()
                .map(JavaType::toErasure)
                .anyMatch(type -> type.getSimpleName().equals(source)
                        || isNamesakeOfTheTarget(method, type)
                                && CONTRACTS.stream()
                                        .anyMatch(contract -> source.equals(contract + type.getSimpleName()))
                        || type.isEquivalentTo(Exception.class) && source.equals(UNEXPECTED_EXCEPTION));
        return named ? Optional.empty() : Optional.of("does not name its source");
    }

    private static boolean isNamesakeOfTheTarget(JavaMethod method, JavaClass source) {
        JavaClass target = method.getRawReturnType();
        return !target.equals(source) && target.getSimpleName().equals(source.getSimpleName());
    }

    private boolean isCalledOnAnotherService(JavaMethod method, Layer layer) {
        return isOutboundPortOperation(method, layer)
                && !clients.servicesImplementing(method.getOwner()).isEmpty();
    }

    private Optional<String> rpcBreach(JavaMethod method) {
        return clients.rpcNamesCalledFor(method.getOwner()).contains(method.getName())
                ? Optional.empty()
                : Optional.of("is not named like an RPC of its service");
    }

    private Optional<String> verbBreach(JavaMethod method, List<String> words, Layer layer) {
        String verb = words.getFirst();
        if (verb.equals("try")) {
            boolean commands = words.stream()
                    .skip(1)
                    .limit(1)
                    .anyMatch(word -> vocabulary.commandVerbs().contains(word.toLowerCase(Locale.ROOT)));
            return commands ? Optional.empty() : Optional.of("tries no command verb of its service");
        }
        boolean known = vocabulary.commandVerbs().contains(verb)
                || vocabulary.readingVerbs().contains(verb)
                || vocabulary.predicateVerbs().contains(verb)
                || vocabulary.refusingVerbs().contains(verb)
                || isOutboundPortOperation(method, layer)
                        && vocabulary.outboundPortVerbs().contains(verb);
        return known ? Optional.empty() : Optional.of("starts with no verb of its service");
    }

    private static boolean isOutboundPortOperation(JavaMethod method, Layer layer) {
        return layer.isOutboundPort() && TypeNames.isOutboundPort(method.getOwner());
    }
}
