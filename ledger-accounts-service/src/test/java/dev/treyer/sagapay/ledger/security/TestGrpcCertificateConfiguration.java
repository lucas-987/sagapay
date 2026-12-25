package dev.treyer.sagapay.ledger.security;

import io.grpc.Attributes;
import io.grpc.ForwardingServerCall.SimpleForwardingServerCall;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;

import java.security.cert.Certificate;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The in-process transport has no TLS session: this gives each of its calls the one the gRPC port
 * would have with the orchestrator, for the tests whose subject is not the connection.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestGrpcCertificateConfiguration {

    @Bean
    @GlobalServerInterceptor
    @Order(Ordered.HIGHEST_PRECEDENCE)
    ServerInterceptor orchestratorCertificateOnEveryCall() throws SSLPeerUnverifiedException {
        SSLSession session = mock(SSLSession.class);
        when(session.getPeerCertificates()).thenReturn(new Certificate[] {
            TestCertificates.read(TestCertificates.shared().resolve("transfer-orchestrator"))
        });
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                    ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                return next.startCall(
                        new SimpleForwardingServerCall<>(call) {
                            @Override
                            public Attributes getAttributes() {
                                return super.getAttributes().toBuilder()
                                        .set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session)
                                        .build();
                            }
                        },
                        headers);
            }
        };
    }
}
