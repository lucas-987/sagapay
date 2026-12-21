package dev.treyer.sagapay.ledger.adapter.in.grpc;

import io.grpc.Status;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerGrpcExceptionAdviceTest {

    private final LedgerGrpcExceptionAdvice advice = new LedgerGrpcExceptionAdvice();

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of(
                        new BadCredentialsException("not authenticated"),
                        Status.Code.UNAUTHENTICATED,
                        "Authentication failed"),
                Arguments.of(new AccessDeniedException("not allowed"), Status.Code.PERMISSION_DENIED, "Access denied"));
    }

    /** The status and the description are those of Spring gRPC, which clients already receive. */
    @ParameterizedTest(name = "{0} is answered {1} and kept as the cause of the status")
    @MethodSource("refusals")
    void aSecurityRefusalKeepsItsExceptionAsTheCauseOfTheStatus(
            RuntimeException refusal, Status.Code code, String description) {
        Status status = advice.statusFromThrowable(refusal);

        assertThat(status.getCode()).isEqualTo(code);
        assertThat(status.getDescription()).isEqualTo(description);
        assertThat(status.getCause()).isSameAs(refusal);
    }
}
