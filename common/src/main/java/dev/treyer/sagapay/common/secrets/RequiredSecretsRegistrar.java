package dev.treyer.sagapay.common.secrets;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Registers no bean: it refuses the start while the configuration classes are still being read. */
class RequiredSecretsRegistrar implements ImportBeanDefinitionRegistrar, EnvironmentAware {

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void registerBeanDefinitions(AnnotationMetadata importer, BeanDefinitionRegistry registry) {
        Map<String, Object> attributes = importer.getAnnotationAttributes(RequiresSecrets.class.getName());
        List<String> missing = Arrays.stream((String[]) attributes.get("value"))
                .filter(this::isWithoutValue)
                .toList();
        if (!missing.isEmpty()) {
            // Names only: the message of a failed start reaches the logs.
            throw new IllegalStateException("missing or empty secrets: " + String.join(", ", missing));
        }
    }

    private boolean isWithoutValue(String secret) {
        String value = environment.getProperty(secret);
        return value == null || value.isBlank();
    }
}
