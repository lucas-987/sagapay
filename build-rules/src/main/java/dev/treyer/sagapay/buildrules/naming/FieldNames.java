package dev.treyer.sagapay.buildrules.naming;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaModifier;

import java.util.Optional;
import java.util.regex.Pattern;

/** A field that holds an outbound port is read at each call, so it carries the name of its port. */
final class FieldNames {

    private static final Pattern PORT_SUFFIX = Pattern.compile("Port$");

    private final String basePackage;

    FieldNames(String basePackage) {
        this.basePackage = basePackage;
    }

    Optional<String> breach(JavaField field) {
        JavaClass type = field.getRawType();
        // The compiler names the fields of what a local class captures.
        if (field.getModifiers().contains(JavaModifier.SYNTHETIC) || !isOutboundPort(type)) {
            return Optional.empty();
        }
        String port =
                TypeNames.decapitalize(PORT_SUFFIX.matcher(type.getSimpleName()).replaceFirst(""));
        boolean named = field.getName().equals(port) || field.getName().equals(TypeNames.pluralOf(port));
        return named
                ? Optional.empty()
                : Optional.of("is not named, in the singular or plural, after its port: " + port);
    }

    // The package is checked first: only a class of this module has a layer.
    private boolean isOutboundPort(JavaClass type) {
        return type.getPackageName().startsWith(basePackage + ".")
                && Layer.of(basePackage, type.getPackageName()).isOutboundPort()
                && type.getEnclosingClass().isEmpty()
                && TypeNames.isOutboundPort(type);
    }
}
