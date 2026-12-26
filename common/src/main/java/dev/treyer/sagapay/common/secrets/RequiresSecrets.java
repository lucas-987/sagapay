package dev.treyer.sagapay.common.secrets;

import org.springframework.context.annotation.Import;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The properties that hold the secrets of an application, which does not start while one has no
 * value. The check precedes every bean: left to binding, an unresolved placeholder is kept as its own
 * text, and a migration would create an account with that guessable password.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(RequiredSecretsRegistrar.class)
public @interface RequiresSecrets {

    String[] value();
}
