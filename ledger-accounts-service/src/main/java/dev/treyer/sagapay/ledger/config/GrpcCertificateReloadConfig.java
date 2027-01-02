package dev.treyer.sagapay.ledger.config;

import dev.treyer.sagapay.common.ssl.ValidatedSslBundleConfig;
import io.grpc.util.AdvancedTlsX509KeyManager;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslManagerBundle;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.KeyManagerFactorySpi;
import javax.net.ssl.ManagerFactoryParameters;

/**
 * The gRPC server takes the key managers of its SSL bundle once, when it starts, so reloading the
 * bundle would not change what it serves. The bundle it is given holds a key manager whose
 * certificate and key are replaced each time the files are reloaded, and is published again with
 * them. The trusted authority stays the one read at startup, in the port and in what is published.
 */
@Configuration(proxyBeanMethods = false)
@Import(ValidatedSslBundleConfig.class)
class GrpcCertificateReloadConfig {

    @Bean
    static BeanPostProcessor grpcServerBundleRegistration(Environment environment) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DefaultSslBundleRegistry registry) {
                    registerServerBundle(
                            registry,
                            environment.getRequiredProperty("ledger.grpc.certificate-bundle"),
                            environment.getRequiredProperty("spring.grpc.server.ssl.bundle"));
                }
                return bean;
            }
        };
    }

    private static void registerServerBundle(
            DefaultSslBundleRegistry registry, String fileBundleName, String serverBundleName) {
        SslBundle files = registry.getBundle(fileBundleName);
        AdvancedTlsX509KeyManager keyManager = new AdvancedTlsX509KeyManager();
        useCertificateOf(files, keyManager);
        KeyStore startupAuthority = files.getStores().getTrustStore();
        SslManagerBundle managers = SslManagerBundle.of(
                factoryOf(keyManager, files.getManagers().getKeyManagerFactory()),
                files.getManagers().getTrustManagerFactory());
        registry.registerBundle(serverBundleName, serverBundleOf(files, startupAuthority, managers));
        registry.addBundleUpdateHandler(fileBundleName, reloaded -> {
            useCertificateOf(reloaded, keyManager);
            // What health and the expiry metric read has to follow what the port serves.
            registry.updateBundle(serverBundleName, serverBundleOf(reloaded, startupAuthority, managers));
        });
    }

    private static SslBundle serverBundleOf(SslBundle files, KeyStore authority, SslManagerBundle managers) {
        SslStoreBundle stores = files.getStores();
        return SslBundle.of(
                SslStoreBundle.of(stores.getKeyStore(), stores.getKeyStorePassword(), authority),
                files.getKey(),
                files.getOptions(),
                files.getProtocol(),
                managers);
    }

    private static void useCertificateOf(SslBundle bundle, AdvancedTlsX509KeyManager keyManager) {
        SslStoreBundle stores = bundle.getStores();
        KeyStore store = stores.getKeyStore();
        String password = stores.getKeyStorePassword();
        try {
            // A bundle made from PEM files holds one entry: the certificate and its key.
            String alias = Collections.list(store.aliases()).getFirst();
            keyManager.updateIdentityCredentials(
                    Arrays.stream(store.getCertificateChain(alias))
                            .map(X509Certificate.class::cast)
                            .toArray(X509Certificate[]::new),
                    (PrivateKey) store.getKey(alias, password == null ? new char[0] : password.toCharArray()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the certificate of the gRPC port cannot be read", e);
        }
    }

    private static KeyManagerFactory factoryOf(KeyManager keyManager, KeyManagerFactory source) {
        KeyManagerFactorySpi spi = new KeyManagerFactorySpi() {
            @Override
            protected void engineInit(KeyStore store, char[] password) {
                // The key manager is already made.
            }

            @Override
            protected void engineInit(ManagerFactoryParameters parameters) {
                // The key manager is already made.
            }

            @Override
            protected KeyManager[] engineGetKeyManagers() {
                return new KeyManager[] {keyManager};
            }
        };
        return new KeyManagerFactory(spi, source.getProvider(), source.getAlgorithm()) {};
    }
}
