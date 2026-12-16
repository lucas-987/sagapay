package dev.treyer.sagapay.buildrules.naming;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import java.util.stream.Collectors;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

/**
 * The naming rules of the backend, shared by every module's architecture test. A violation names
 * the class, method or field below the base package, and the rule it breaks. The methods of a Spring
 * Data repository are not judged: their name can be the query itself.
 */
public final class NamingRules {

    private NamingRules() {}

    public static ArchRule namesFollowTheDomain(String basePackage, Vocabulary vocabulary) {
        return classes().should(new FollowTheVocabulary(basePackage, vocabulary));
    }

    private static final class FollowTheVocabulary extends ArchCondition<JavaClass> {

        private final String basePackage;
        private final TypeNames typeNames;
        private final MethodNames methodNames;
        private final FieldNames fieldNames;

        FollowTheVocabulary(String basePackage, Vocabulary vocabulary) {
            super("be named after the domain's vocabulary");
            this.basePackage = basePackage;
            ServiceClients clients = new ServiceClients(basePackage);
            this.typeNames = new TypeNames(vocabulary, clients);
            this.methodNames = new MethodNames(vocabulary, clients);
            this.fieldNames = new FieldNames(basePackage);
        }

        @Override
        public void check(JavaClass type, ConditionEvents events) {
            Layer layer = Layer.of(basePackage, type.getPackageName());
            if (layer.isGenerated() || isUnnamed(type)) {
                return;
            }
            String name = type.getName().substring(basePackage.length() + 1).replace('$', '.');
            typeNames.breaches(type, layer).forEach(breach -> report(events, type, name, breach));
            for (JavaField field : type.getFields()) {
                fieldNames
                        .breach(field)
                        .ifPresent(breach -> report(events, type, name + "." + field.getName(), breach));
            }
            if (TypeNames.isSpringDataRepository(type)) {
                return;
            }
            for (JavaMethod method : type.getMethods()) {
                String parameters = method.getRawParameterTypes().stream()
                        .map(JavaClass::getSimpleName)
                        .collect(Collectors.joining(", ", "(", ")"));
                methodNames
                        .breaches(method, layer)
                        .forEach(breach -> report(events, type, name + "." + method.getName() + parameters, breach));
            }
        }

        private static boolean isUnnamed(JavaClass type) {
            // The compiler marks the class it makes of an annotated package as synthetic.
            return type.isAnonymousClass() || type.getModifiers().contains(JavaModifier.SYNTHETIC);
        }

        private static void report(ConditionEvents events, JavaClass type, String element, String breach) {
            events.add(SimpleConditionEvent.violated(type, element + ": " + breach));
        }
    }
}
