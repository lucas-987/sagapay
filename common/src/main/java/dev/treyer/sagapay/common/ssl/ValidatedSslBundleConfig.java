package dev.treyer.sagapay.common.ssl;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.ssl.SslBundleRegistrar;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The registry of the SSL bundles, which takes a reloaded bundle only once its key store and its
 * trust store both load, so that health, metrics and connections never see a set broken in part.
 * Spring Boot loads the stores of a PEM bundle on first use, and its reload publishes the bundle
 * before anything has read them. The refused reload is logged by the thread that watches the files.
 */
@Configuration(proxyBeanMethods = false)
public class ValidatedSslBundleConfig {

    @Bean
    DefaultSslBundleRegistry sslBundleRegistry(ObjectProvider<SslBundleRegistrar> registrars) {
        DefaultSslBundleRegistry registry = new DefaultSslBundleRegistry() {
            @Override
            public void updateBundle(String name, SslBundle updatedBundle) {
                // Reading a store loads it, and fails on a file that does not make one.
                SslStoreBundle stores = updatedBundle.getStores();
                stores.getKeyStore();
                stores.getTrustStore();
                super.updateBundle(name, updatedBundle);
            }
        };
        registrars.orderedStream().forEach(registrar -> registrar.registerBundles(registry));
        return registry;
    }
}
