package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.common.ssl.ValidatedSslBundleConfig;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.LedgerGrpcConnection;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.LedgerTokenProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;

/**
 * The channel name selects the {@code spring.grpc.client.channel.ledger.*} properties. A channel
 * takes the certificate of its SSL bundle once, when it is made: a reloaded bundle takes a new one,
 * and a new token with it.
 */
@Configuration
@Import(ValidatedSslBundleConfig.class)
class LedgerGrpcChannelConfig {

    private static final String CHANNEL_NAME = "ledger";

    @Bean
    LedgerGrpcConnection ledgerConnection(
            GrpcChannelFactory channelFactory,
            SslBundles bundles,
            LedgerTokenProvider tokenProvider,
            @Value("${spring.grpc.client.channel.ledger.ssl.bundle}") String channelSslBundle) {
        LedgerGrpcConnection connection = new LedgerGrpcConnection(channelFactory.createChannel(CHANNEL_NAME));
        bundles.addBundleUpdateHandler(
                channelSslBundle,
                reloaded -> connection.renewCertificate(
                        channelFactory.createChannel(CHANNEL_NAME), tokenProvider::renewCertificate));
        return connection;
    }
}
