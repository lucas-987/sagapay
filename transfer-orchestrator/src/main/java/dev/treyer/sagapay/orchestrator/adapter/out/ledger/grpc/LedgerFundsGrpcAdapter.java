package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import com.google.protobuf.Timestamp;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.PostTransferRequest;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerRejectedException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerUnavailableException;
import dev.treyer.sagapay.orchestrator.config.LedgerProperties;
import dev.treyer.sagapay.orchestrator.domain.TransferReservationResult;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * The deadline is set on the gRPC call rather than with Resilience4j's
 * {@code @TimeLimiter}, which only wraps methods returning {@code CompletionStage}.
 * A definitive refusal from the ledger becomes {@link LedgerRejectedException}
 * (the saga fails the transfer); anything else is {@link
 * LedgerUnavailableException} (the resumption job retries). That includes every credential
 * problem: the ledger is not wrong about the request, the orchestrator has no accepted token yet.
 */
@Component
public class LedgerFundsGrpcAdapter implements LedgerFundsPort {

    /**
     * Codes the ledger uses when the request is at fault, or when its own code failed in a way no
     * other attempt would change ({@code INTERNAL}, a bug rather than a state that passes).
     */
    private static final Set<Status.Code> REJECTION_CODES = Set.of(
            Status.Code.NOT_FOUND, Status.Code.INVALID_ARGUMENT, Status.Code.ALREADY_EXISTS, Status.Code.INTERNAL);

    private static final Logger log = LoggerFactory.getLogger(LedgerFundsGrpcAdapter.class);
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of(HttpHeaders.AUTHORIZATION, Metadata.ASCII_STRING_MARSHALLER);
    private static final String GRPC_STATUS_LOG_FIELD = "grpc.status";

    private final LedgerGrpcConnection ledgerConnection;
    private final LedgerServiceGrpc.LedgerServiceBlockingStub stub;
    private final long deadlineMs;
    private final LedgerTokenProvider tokenProvider;
    private final LedgerRejectedCallTracer rejectedCallTracer;

    public LedgerFundsGrpcAdapter(
            LedgerGrpcConnection ledgerConnection,
            LedgerProperties properties,
            LedgerTokenProvider tokenProvider,
            LedgerRejectedCallTracer rejectedCallTracer) {
        this.ledgerConnection = ledgerConnection;
        this.stub = LedgerServiceGrpc.newBlockingStub(ledgerConnection);
        this.deadlineMs = properties.grpc().deadlineMs();
        this.tokenProvider = tokenProvider;
        this.rejectedCallTracer = rejectedCallTracer;
    }

    /**
     * Always the service's own token, never the caller's: the ledger's API is for services. The
     * token is fetched before the deadline starts, which then covers the call alone.
     */
    private LedgerServiceGrpc.LedgerServiceBlockingStub newAuthenticatedStub() {
        String token;
        try {
            token = tokenProvider.token();
        } catch (LedgerTokenUnavailableException e) {
            throw new LedgerUnavailableException(e);
        }
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, OAuth2AccessToken.TokenType.BEARER.getValue() + " " + token);
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS);
    }

    /** The token is fetched and sent on a connection made with the same certificate. */
    private <R> R callLedger(Function<LedgerServiceGrpc.LedgerServiceBlockingStub, R> rpc) {
        return ledgerConnection.runWithSameCertificate(() -> {
            LedgerServiceGrpc.LedgerServiceBlockingStub call = newAuthenticatedStub();
            try {
                return rpc.apply(call);
            } catch (StatusRuntimeException e) {
                throw classify(e);
            }
        });
    }

    @Override
    @CircuitBreaker(name = "ledger", fallbackMethod = "reserveFundsFallback")
    public TransferReservationResult reserveFunds(
            String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
        ReserveFundsResponse response = callLedger(call -> call.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(fromAccountId.toString())
                .setToAccountId(toAccountId.toString())
                .setAmount(protoMoneyFromMoney(amount))
                .build()));

        return switch (response.getStatus()) {
            case STATUS_OK ->
                new TransferReservationResult.Ok(UUID.fromString(response.getReservationId()), expiresAt(response));
            case STATUS_INSUFFICIENT_FUNDS -> new TransferReservationResult.InsufficientFunds();
            default -> throw new IllegalStateException("unexpected ReserveFunds status: " + response.getStatus());
        };
    }

    /** The confirmation deadline depends on this date, so an answer without it is not guessed around. */
    private static Instant expiresAt(ReserveFundsResponse response) {
        if (!response.hasExpiresAt()) {
            throw new IllegalStateException(
                    "reservation of transfer " + response.getReservationId() + " came without its expiry");
        }
        Timestamp expiresAt = response.getExpiresAt();
        return Instant.ofEpochSecond(expiresAt.getSeconds(), expiresAt.getNanos());
    }

    /** Found by Resilience4j through its signature. It also receives the
     * exceptions the breaker ignores, hence the rejection passthrough. */
    @SuppressWarnings("unused")
    private TransferReservationResult reserveFundsFallback(
            String transferId, UUID fromAccountId, UUID toAccountId, Money amount, Throwable t) {
        throw fallbackExceptionFromThrowable(LedgerServiceGrpc.getReserveFundsMethod(), t);
    }

    @Override
    @CircuitBreaker(name = "ledger", fallbackMethod = "postTransferFallback")
    public void postTransfer(String transferId, UUID fromAccountId, UUID toAccountId, Money amount) {
        callLedger(call -> call.postTransfer(PostTransferRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(fromAccountId.toString())
                .setToAccountId(toAccountId.toString())
                .setAmount(protoMoneyFromMoney(amount))
                .build()));
    }

    @SuppressWarnings("unused")
    private void postTransferFallback(
            String transferId, UUID fromAccountId, UUID toAccountId, Money amount, Throwable t) {
        throw fallbackExceptionFromThrowable(LedgerServiceGrpc.getPostTransferMethod(), t);
    }

    @Override
    @CircuitBreaker(name = "ledger", fallbackMethod = "releaseReservationFallback")
    public void releaseReservation(String transferId, UUID reservationId) {
        callLedger(call -> call.releaseReservation(ReleaseReservationRequest.newBuilder()
                .setTransferId(transferId)
                .setReservationId(reservationId.toString())
                .build()));
    }

    @SuppressWarnings("unused")
    private void releaseReservationFallback(String transferId, UUID reservationId, Throwable t) {
        throw fallbackExceptionFromThrowable(LedgerServiceGrpc.getReleaseReservationMethod(), t);
    }

    private RuntimeException classify(StatusRuntimeException e) {
        Status.Code code = e.getStatus().getCode();
        if (REJECTION_CODES.contains(code)) {
            return new LedgerRejectedException(
                    new TransferSagaStep.Rejection(code.name(), e.getStatus().getDescription()), e);
        }
        if (code == Status.Code.UNAUTHENTICATED) {
            // Another attempt with the same token would be refused the same way.
            tokenProvider.drop();
        }
        if (code == Status.Code.UNAUTHENTICATED || code == Status.Code.PERMISSION_DENIED) {
            log.warn("ledger refused the service token", kv(GRPC_STATUS_LOG_FIELD, code.name()));
        }
        return new LedgerUnavailableException(e);
    }

    private RuntimeException fallbackExceptionFromThrowable(MethodDescriptor<?, ?> method, Throwable t) {
        if (t instanceof CallNotPermittedException rejection) {
            rejectedCallTracer.traceRejectedCall(method, rejection);
        }
        if (t instanceof LedgerRejectedException || t instanceof LedgerUnavailableException) {
            return (RuntimeException) t;
        }
        return new LedgerUnavailableException(t);
    }

    private static dev.treyer.sagapay.common.v1.Money protoMoneyFromMoney(Money money) {
        return dev.treyer.sagapay.common.v1.Money.newBuilder()
                .setCurrency(money.currency().getCurrencyCode())
                .setAmount(money.toPlainString())
                .build();
    }
}
