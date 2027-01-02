package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestCertificates;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * Settings can weaken the transport of the gRPC port, never the check of the token: a connection
 * that proves no certificate has its calls refused, the orchestrator's own token included.
 */
class GrpcUnverifiedCertificateTest {

    private static final KeySetServer IDENTITY_PROVIDER = new KeySetServer();

    @AfterAll
    static void stopIdentityProvider() {
        IDENTITY_PROVIDER.stop();
    }

    private static void identityProvider(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY_PROVIDER::url);
    }

    private static void assertCallRefused(int port, ChannelCredentials credentials) {
        ManagedChannel channel = Grpc.newChannelBuilder("localhost:" + port, credentials)
                .overrideAuthority("ledger-accounts-service")
                .build();
        try {
            assertThatThrownBy(() -> LedgerServiceGrpc.newBlockingStub(channel)
                            .withInterceptors(TestTokens.serviceCredentials())
                            .withDeadlineAfter(10, TimeUnit.SECONDS)
                            .getBalance(GetBalanceRequest.newBuilder()
                                    .setAccountId(UUID.randomUUID().toString())
                                    .build()))
                    .asInstanceOf(type(StatusRuntimeException.class))
                    .extracting(e -> e.getStatus().getCode(), e -> e.getStatus().getDescription())
                    .containsExactly(Status.Code.UNAUTHENTICATED, "Authentication failed");
        } finally {
            channel.shutdownNow();
        }
    }

    @Nested
    @SpringBootTest(properties = {"spring.grpc.server.port=0", "spring.grpc.server.ssl.client-auth=OPTIONAL"})
    @Import(TestcontainersConfiguration.class)
    class WithAnOptionalClientCertificate {

        @LocalGrpcServerPort
        private int port;

        @DynamicPropertySource
        static void realm(DynamicPropertyRegistry registry) {
            identityProvider(registry);
        }

        @Test
        void aClientThatPresentsNoCertificateIsRefused() throws IOException {
            assertCallRefused(
                    port,
                    TlsChannelCredentials.newBuilder()
                            .trustManager(TestCertificates.shared()
                                    .resolve("ca/ca.crt")
                                    .toFile())
                            .build());
        }
    }

    @Nested
    @SpringBootTest(properties = {"spring.grpc.server.port=0", "spring.grpc.server.ssl.enabled=false"})
    @Import(TestcontainersConfiguration.class)
    class WithoutTls {

        @LocalGrpcServerPort
        private int port;

        @DynamicPropertySource
        static void realm(DynamicPropertyRegistry registry) {
            identityProvider(registry);
        }

        @Test
        void aCallOverPlaintextIsRefused() {
            assertCallRefused(port, InsecureChannelCredentials.create());
        }
    }
}
