package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.ReservationJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.domain.ReservationStatus;
import dev.treyer.sagapay.ledger.security.KeySetServer;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The gRPC API admits a service token only. The keys are served by a
 * local HTTP server standing in for the identity provider.
 */
@SpringBootTest
@AutoConfigureTestGrpcTransport
@Import({TestcontainersConfiguration.class, TestGrpcCertificateConfiguration.class})
class GrpcServiceTokenTest {

    private static final String RECIPIENT = UUID.randomUUID().toString();

    private static final KeySetServer IDENTITY_PROVIDER = new KeySetServer();

    @DynamicPropertySource
    static void identityProvider(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY_PROVIDER::url);
    }

    @AfterAll
    static void stopIdentityProvider() {
        IDENTITY_PROVIDER.stop();
    }

    @Autowired
    private GrpcChannelFactory channelFactory;

    @Autowired
    private AccountJpaRepository accounts;

    @Autowired
    private ReservationJpaRepository reservations;

    private UUID newAccount() {
        return accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", new BigDecimal("100.0000")))
                .getId();
    }

    /** A reservation needs a recipient that exists. */
    private String existingRecipient() {
        UUID recipient = UUID.fromString(RECIPIENT);
        if (accounts.findById(recipient).isEmpty()) {
            accounts.save(new Account(recipient, "test-" + recipient, "Test Recipient", "EUR", BigDecimal.ZERO));
        }
        return RECIPIENT;
    }

    private ReserveFundsResponse reserve(String transferId, UUID accountId, String authorization) {
        Metadata headers = new Metadata();
        if (authorization != null) {
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), authorization);
        }
        return LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(transferId)
                        .setFromAccountId(accountId.toString())
                        .setToAccountId(existingRecipient())
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount("40.00")
                                .build())
                        .build());
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of("no token", null, Status.Code.UNAUTHENTICATED),
                Arguments.of("another scheme", "Basic dXNlcjpwYXNz", Status.Code.UNAUTHENTICATED),
                Arguments.of("a scheme with no token and no space", "Bearer", Status.Code.UNAUTHENTICATED),
                Arguments.of("a token with whitespace inside", "Bearer not a jwt", Status.Code.UNAUTHENTICATED),
                Arguments.of("a malformed token", "Bearer not-a-jwt", Status.Code.UNAUTHENTICATED),
                Arguments.of(
                        "a token signed by another key",
                        "Bearer "
                                + TestTokens.serviceToken().signedByAnotherKey().build(),
                        Status.Code.UNAUTHENTICATED),
                Arguments.of(
                        "a token from another issuer",
                        "Bearer "
                                + TestTokens.serviceToken()
                                        .issuer("https://other-issuer.test/realms/sagapay")
                                        .build(),
                        Status.Code.UNAUTHENTICATED),
                Arguments.of(
                        "an expired token",
                        "Bearer " + TestTokens.serviceToken().expired().build(),
                        Status.Code.UNAUTHENTICATED),
                Arguments.of(
                        "a token not yet valid",
                        "Bearer " + TestTokens.serviceToken().notYetValid().build(),
                        Status.Code.UNAUTHENTICATED),
                Arguments.of(
                        "a token of another type",
                        "Bearer " + TestTokens.serviceToken().type("logout+jwt").build(),
                        Status.Code.UNAUTHENTICATED),
                Arguments.of(
                        "a token for another audience",
                        "Bearer "
                                + TestTokens.serviceToken()
                                        .audience("api-gateway")
                                        .build(),
                        Status.Code.PERMISSION_DENIED),
                Arguments.of(
                        "a token with no audience",
                        "Bearer " + TestTokens.serviceToken().audience().build(),
                        Status.Code.PERMISSION_DENIED),
                Arguments.of(
                        "a token without the scope",
                        "Bearer "
                                + TestTokens.serviceToken()
                                        .scope("openid profile")
                                        .build(),
                        Status.Code.PERMISSION_DENIED),
                Arguments.of(
                        "a token with no scope claim",
                        "Bearer " + TestTokens.serviceToken().scope(null).build(),
                        Status.Code.PERMISSION_DENIED),
                Arguments.of(
                        "a token with an empty scope",
                        "Bearer " + TestTokens.serviceToken().scope("").build(),
                        Status.Code.PERMISSION_DENIED),
                Arguments.of(
                        "a token whose scope only starts like the required one",
                        "Bearer "
                                + TestTokens.serviceToken()
                                        .scope("ledger:writeall")
                                        .build(),
                        Status.Code.PERMISSION_DENIED));
    }

    @ParameterizedTest(name = "{0} is refused with {2} and nothing is written")
    @MethodSource("refusals")
    void aRefusedCallWritesNothing(String ignoredName, String authorization, Status.Code expected) {
        UUID accountId = newAccount();
        String transferId = UUID.randomUUID().toString();

        assertThatThrownBy(() -> reserve(transferId, accountId, authorization))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(expected));

        assertThat(reservations.findByTransferId(transferId)).isEmpty();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("100.0000");
        assertThat(reservations.sumAmountByAccountIdAndStatus(accountId, ReservationStatus.ACTIVE))
                .isEqualByComparingTo("0");
    }

    @ParameterizedTest(name = "a bearer scheme with {0} is refused as unauthenticated and nothing is written")
    @MethodSource("emptyBearerTokens")
    void anEmptyBearerTokenIsRefusedAsUnauthenticatedBeforeTheRpc(String ignoredName, String authorization) {
        UUID accountId = newAccount();
        String transferId = UUID.randomUUID().toString();

        assertThatThrownBy(() -> reserve(transferId, accountId, authorization))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
                    assertThat(e.getStatus().getDescription()).isEqualTo("Authentication failed");
                });

        assertThat(reservations.findByTransferId(transferId)).isEmpty();
    }

    static Stream<Arguments> emptyBearerTokens() {
        return Stream.of(
                Arguments.of("no token", "Bearer "),
                Arguments.of("a blank token", "Bearer    "),
                Arguments.of("no token, the scheme in lower case", "bearer "));
    }

    static Stream<Arguments> acceptedCalls() {
        return Stream.of(
                Arguments.of(
                        "a token with the audience and the scope",
                        "Bearer " + TestTokens.serviceToken().build()),
                Arguments.of(
                        "the audience among several and the scope among several",
                        "Bearer "
                                + TestTokens.serviceToken()
                                        .audience("account", "ledger-accounts-service")
                                        .scope("profile ledger:write email")
                                        .build()),
                Arguments.of(
                        "the bearer scheme in lower case",
                        "bearer " + TestTokens.serviceToken().build()));
    }

    @ParameterizedTest(name = "{0} reaches the RPC")
    @MethodSource("acceptedCalls")
    void aCallThatMeetsEveryRequirementReachesTheRpc(String ignoredName, String authorization) {
        UUID accountId = newAccount();
        String transferId = UUID.randomUUID().toString();

        ReserveFundsResponse response = reserve(transferId, accountId, authorization);

        assertThat(response.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
        assertThat(reservations.findByTransferId(transferId)).isPresent();
    }

    @Test
    void theKeysAreNotReadAgainOnceCached() {
        UUID accountId = newAccount();
        reserve(
                UUID.randomUUID().toString(),
                accountId,
                "Bearer " + TestTokens.serviceToken().build());
        int readsBefore = IDENTITY_PROVIDER.reads();

        for (int i = 0; i < 3; i++) {
            reserve(
                    UUID.randomUUID().toString(),
                    accountId,
                    "Bearer " + TestTokens.serviceToken().build());
        }

        assertThat(IDENTITY_PROVIDER.reads() - readsBefore).isZero();
    }
}
