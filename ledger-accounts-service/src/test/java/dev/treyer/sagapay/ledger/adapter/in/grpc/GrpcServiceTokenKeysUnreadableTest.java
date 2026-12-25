package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A ledger that never read the realm's keys cannot tell a good token from a bad one: it refuses
 * the call as unauthenticated, like any token it cannot verify.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@AutoConfigureTestGrpcTransport
@AutoConfigureTracing
@Import({
    TestcontainersConfiguration.class,
    LedgerGrpcServerSpanTest.Recording.class,
    TestGrpcCertificateConfiguration.class
})
class GrpcServiceTokenKeysUnreadableTest {

    private static final String UNREACHABLE_KEY_SET = unreachableKeySet();

    private static String unreachableKeySet() {
        KeySetServer stopped = new KeySetServer();
        String url = stopped.url();
        stopped.stop();
        return url;
    }

    @DynamicPropertySource
    static void realm(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> UNREACHABLE_KEY_SET);
    }

    @Autowired
    private GrpcChannelFactory channelFactory;

    @Autowired
    private LedgerGrpcServerSpanTest.RecordingSpanProcessor spans;

    @Test
    void aValidTokenIsRefusedAsUnauthenticatedWhenTheKeysCannotBeRead(CapturedOutput output) {
        String token = TestTokens.serviceToken().build();
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        spans.forget();

        assertThatThrownBy(() -> LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                        .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                        .releaseReservation(ReleaseReservationRequest.newBuilder()
                                .setTransferId(UUID.randomUUID().toString())
                                .setReservationId(UUID.randomUUID().toString())
                                .build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
                    assertThat(e.getStatus().getDescription()).isEqualTo("Authentication failed");
                });

        // No fault of the token was established, so the line names none.
        assertThat(LedgerGrpcRefusedCallTest.theOnlyRefusalLogged(output))
                .isEqualTo(Map.of(
                        "level", "WARN",
                        "message", "rpc refused, no valid service token",
                        "rpc.service", "sagapay.ledger.v1.LedgerService",
                        "rpc.method", "ReleaseReservation",
                        "rpc.grpc.status_code", 16,
                        "traceId",
                                LedgerGrpcRefusedCallTest.theServerTraceId(
                                        spans, "sagapay.ledger.v1.LedgerService/ReleaseReservation")));
        assertThat(output.getOut()).doesNotContain(token);
    }
}
