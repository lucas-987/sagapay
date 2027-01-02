package dev.treyer.sagapay.ledger.adapter.in.grpc;

import dev.treyer.sagapay.common.v1.Money;
import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.adapter.out.persistence.postgres.AccountJpaRepository;
import dev.treyer.sagapay.ledger.domain.Account;
import dev.treyer.sagapay.ledger.security.TestGrpcCertificateConfiguration;
import dev.treyer.sagapay.ledger.security.TestJwtConfiguration;
import dev.treyer.sagapay.ledger.security.TestTokens;
import dev.treyer.sagapay.ledger.v1.GetBalanceRequest;
import dev.treyer.sagapay.ledger.v1.GetBalanceResponse;
import dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc;
import dev.treyer.sagapay.ledger.v1.PostTransferRequest;
import dev.treyer.sagapay.ledger.v1.PostTransferResponse;
import dev.treyer.sagapay.ledger.v1.ReleaseReservationRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsRequest;
import dev.treyer.sagapay.ledger.v1.ReserveFundsResponse;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The RPCs, called with a valid service token; the lock itself is tested by
 * {@code GrpcServiceTokenTest}.
 */
@SpringBootTest
@AutoConfigureTestGrpcTransport
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class, TestGrpcCertificateConfiguration.class})
class LedgerGrpcAdapterTest {

    private static final String RECIPIENT = UUID.randomUUID().toString();

    @Autowired
    private GrpcChannelFactory channelFactory;

    @Autowired
    private AccountJpaRepository accounts;

    private LedgerServiceGrpc.LedgerServiceBlockingStub client;

    @BeforeEach
    void setUp() {
        client = LedgerServiceGrpc.newBlockingStub(channelFactory.createChannel("test"))
                .withInterceptors(TestTokens.serviceCredentials());
        // A reservation needs a recipient that exists.
        UUID recipient = UUID.fromString(RECIPIENT);
        if (accounts.findById(recipient).isEmpty()) {
            accounts.save(new Account(recipient, "test-" + recipient, "Test Recipient", "EUR", BigDecimal.ZERO));
        }
    }

    @Test
    void reserveFundsUnknownRecipientReturnsNotFound() {
        UUID accountId = newAccount("100.0000");
        String unknown = UUID.randomUUID().toString();

        assertThatThrownBy(() -> client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(accountId.toString())
                        .setToAccountId(unknown)
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount("30.00")
                                .build())
                        .build()))
                .isInstanceOf(StatusRuntimeException.class)
                .hasMessage("NOT_FOUND: unknown account " + unknown);
    }

    private UUID newAccount(String balance) {
        return accounts.save(new Account("test-" + UUID.randomUUID(), "Test User", "EUR", new BigDecimal(balance)))
                .getId();
    }

    @Test
    void getBalanceReturnsAccountBalance() {
        UUID accountId = newAccount("42.5000");

        GetBalanceResponse response = client.getBalance(GetBalanceRequest.newBuilder()
                .setAccountId(accountId.toString())
                .build());

        assertThat(response.getBalance().getAmount()).isEqualTo("42.5000");
        assertThat(response.getBalance().getCurrency()).isEqualTo("EUR");
    }

    @Test
    void getBalanceUnknownAccountReturnsNotFound() {
        String unknownId = UUID.randomUUID().toString();

        assertThatThrownBy(() -> client.getBalance(
                        GetBalanceRequest.newBuilder().setAccountId(unknownId).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND);
                    assertThat(e.getStatus().getDescription()).isEqualTo("unknown account " + unknownId);
                });
    }

    @Test
    void reserveFundsUnknownSenderReturnsNotFound() {
        String unknown = UUID.randomUUID().toString();

        assertThatThrownBy(() -> client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(unknown)
                        .setToAccountId(RECIPIENT)
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount("30.00")
                                .build())
                        .build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND);
                    assertThat(e.getStatus().getDescription()).isEqualTo("unknown account " + unknown);
                });
    }

    @Test
    void postTransferUnknownRecipientReturnsNotFound() {
        UUID from = newAccount("100.0000");
        String unknown = UUID.randomUUID().toString();

        assertThatThrownBy(() -> client.postTransfer(PostTransferRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(from.toString())
                        .setToAccountId(unknown)
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount("30.00")
                                .build())
                        .build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND);
                    assertThat(e.getStatus().getDescription()).isEqualTo("unknown account " + unknown);
                });
    }

    @Test
    void getBalanceMalformedAccountIdReturnsInvalidArgument() {
        assertThatThrownBy(() -> client.getBalance(GetBalanceRequest.newBuilder()
                        .setAccountId("not-a-uuid")
                        .build()))
                .isInstanceOf(StatusRuntimeException.class)
                .hasMessageContaining("INVALID_ARGUMENT");
    }

    @Test
    void reserveFundsSufficientFundsReturnsOk() {
        UUID accountId = newAccount("100.0000");

        ReserveFundsResponse response = client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(UUID.randomUUID().toString())
                .setFromAccountId(accountId.toString())
                .setToAccountId(RECIPIENT)
                .setAmount(
                        Money.newBuilder().setCurrency("EUR").setAmount("40.00").build())
                .build());

        assertThat(response.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
        assertThat(response.getReservationId()).isNotBlank();
        assertThat(response.getExpiresAt().getSeconds())
                .isGreaterThan(Instant.now().getEpochSecond());
    }

    @Test
    void reserveFundsCurrencyMismatchReturnsInvalidArgument() {
        UUID accountId = newAccount("100.0000");

        assertThatThrownBy(() -> client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(accountId.toString())
                        .setToAccountId(RECIPIENT)
                        .setAmount(Money.newBuilder()
                                .setCurrency("USD")
                                .setAmount("10.00")
                                .build())
                        .build()))
                .isInstanceOf(StatusRuntimeException.class)
                .hasMessageContaining("INVALID_ARGUMENT");
    }

    @ParameterizedTest(name = "a reservation of \"{0}\" EUR is an invalid argument")
    @ValueSource(strings = {"1e3", "+5", "-5", "80.001", "10.12345", "10000000000000000"})
    void reserveFundsInvalidAmountReturnsInvalidArgument(String amount) {
        UUID accountId = newAccount("100.0000");

        assertThatThrownBy(() -> client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(accountId.toString())
                        .setToAccountId(RECIPIENT)
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount(amount)
                                .build())
                        .build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
                    assertThat(e.getStatus().getDescription()).isEqualTo("malformed amount: " + amount + " EUR");
                });
    }

    @Test
    void reserveFundsInsufficientFundsReturnsInsufficientFundsStatus() {
        UUID accountId = newAccount("10.0000");

        ReserveFundsResponse response = client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(UUID.randomUUID().toString())
                .setFromAccountId(accountId.toString())
                .setToAccountId(RECIPIENT)
                .setAmount(
                        Money.newBuilder().setCurrency("EUR").setAmount("40.00").build())
                .build());

        assertThat(response.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_INSUFFICIENT_FUNDS);
    }

    @Test
    void reserveFundsThenPostTransferMovesFundsBetweenAccounts() {
        UUID from = newAccount("100.0000");
        UUID to = newAccount("0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newBuilder().setCurrency("EUR").setAmount("30.00").build();

        ReserveFundsResponse reserve = client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(from.toString())
                .setToAccountId(to.toString())
                .setAmount(amount)
                .build());
        assertThat(reserve.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);

        PostTransferResponse posted = client.postTransfer(PostTransferRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(from.toString())
                .setToAccountId(to.toString())
                .setAmount(amount)
                .build());
        assertThat(posted.getPosted()).isTrue();

        GetBalanceResponse fromBalance = client.getBalance(
                GetBalanceRequest.newBuilder().setAccountId(from.toString()).build());
        GetBalanceResponse toBalance = client.getBalance(
                GetBalanceRequest.newBuilder().setAccountId(to.toString()).build());
        assertThat(fromBalance.getBalance().getAmount()).isEqualTo("70.0000");
        assertThat(toBalance.getBalance().getAmount()).isEqualTo("30.0000");
    }

    @Test
    void releaseReservationFreesTheHoldForANewReservation() {
        UUID accountId = newAccount("100.0000");
        String transferId = UUID.randomUUID().toString();
        ReserveFundsResponse reserve = client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(accountId.toString())
                .setToAccountId(RECIPIENT)
                .setAmount(
                        Money.newBuilder().setCurrency("EUR").setAmount("40.00").build())
                .build());
        assertThat(reserve.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);

        client.releaseReservation(ReleaseReservationRequest.newBuilder()
                .setTransferId(transferId)
                .setReservationId(reserve.getReservationId())
                .build());

        // GetBalance has no held amount, so the release shows indirectly: 40 + 90 > 100
        // fits only once the first hold is gone.
        ReserveFundsResponse secondReserve = client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(UUID.randomUUID().toString())
                .setFromAccountId(accountId.toString())
                .setToAccountId(RECIPIENT)
                .setAmount(
                        Money.newBuilder().setCurrency("EUR").setAmount("90.00").build())
                .build());
        assertThat(secondReserve.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
    }

    @Test
    void postTransferToAnotherRecipientThanReservedReturnsNotFound() {
        UUID from = newAccount("100.0000");
        UUID reservedTo = newAccount("0.0000");
        UUID otherTo = newAccount("0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newBuilder().setCurrency("EUR").setAmount("30.00").build();
        client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(from.toString())
                .setToAccountId(reservedTo.toString())
                .setAmount(amount)
                .build());

        assertThatThrownBy(() -> client.postTransfer(PostTransferRequest.newBuilder()
                        .setTransferId(transferId)
                        .setFromAccountId(from.toString())
                        .setToAccountId(otherTo.toString())
                        .setAmount(amount)
                        .build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND);
                    assertThat(e.getStatus().getDescription())
                            .isEqualTo("no ACTIVE reservation for transferId " + transferId + " matching account "
                                    + from + ", recipient " + otherTo + " and amount 30.0000");
                });

        assertThat(client.getBalance(GetBalanceRequest.newBuilder()
                                .setAccountId(from.toString())
                                .build())
                        .getBalance()
                        .getAmount())
                .isEqualTo("100.0000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-uuid"})
    void reserveFundsWithoutAValidRecipientReturnsInvalidArgument(String recipient) {
        UUID accountId = newAccount("100.0000");

        assertThatThrownBy(() -> client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(UUID.randomUUID().toString())
                        .setFromAccountId(accountId.toString())
                        .setToAccountId(recipient)
                        .setAmount(Money.newBuilder()
                                .setCurrency("EUR")
                                .setAmount("10.00")
                                .build())
                        .build()))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
    }

    @Test
    void reserveFundsReplayedAnswersTheFirstReservation() {
        // The first call holds the whole balance: computed again, the replay would be refused.
        UUID accountId = newAccount("40.0000");
        ReserveFundsRequest request = reserveRequest(accountId, "40.00");

        ReserveFundsResponse first = client.reserveFunds(request);
        ReserveFundsResponse replay = client.reserveFunds(request);

        assertThat(first.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_OK);
        assertThat(replay).isEqualTo(first);
    }

    @Test
    void reserveFundsReplayedAnswersTheStoredRefusalOnceTheFundsAreBack() {
        UUID accountId = newAccount("50.0000");
        ReserveFundsRequest other = reserveRequest(accountId, "20.00");
        String otherReservationId = client.reserveFunds(other).getReservationId();
        ReserveFundsRequest request = reserveRequest(accountId, "40.00");

        ReserveFundsResponse first = client.reserveFunds(request);
        client.releaseReservation(ReleaseReservationRequest.newBuilder()
                .setTransferId(other.getTransferId())
                .setReservationId(otherReservationId)
                .build());
        ReserveFundsResponse replay = client.reserveFunds(request);

        assertThat(first.getStatus()).isEqualTo(ReserveFundsResponse.Status.STATUS_INSUFFICIENT_FUNDS);
        assertThat(replay).isEqualTo(first);
    }

    private static ReserveFundsRequest reserveRequest(UUID accountId, String amount) {
        return ReserveFundsRequest.newBuilder()
                .setTransferId(UUID.randomUUID().toString())
                .setFromAccountId(accountId.toString())
                .setToAccountId(RECIPIENT)
                .setAmount(
                        Money.newBuilder().setCurrency("EUR").setAmount(amount).build())
                .build();
    }

    @Test
    void reserveFundsReplayedWithAnotherRecipientReturnsAlreadyExists() {
        UUID from = newAccount("100.0000");
        UUID reservedTo = newAccount("0.0000");
        UUID otherTo = newAccount("0.0000");
        String transferId = UUID.randomUUID().toString();
        Money amount = Money.newBuilder().setCurrency("EUR").setAmount("30.00").build();
        client.reserveFunds(ReserveFundsRequest.newBuilder()
                .setTransferId(transferId)
                .setFromAccountId(from.toString())
                .setToAccountId(reservedTo.toString())
                .setAmount(amount)
                .build());

        assertThatThrownBy(() -> client.reserveFunds(ReserveFundsRequest.newBuilder()
                        .setTransferId(transferId)
                        .setFromAccountId(from.toString())
                        .setToAccountId(otherTo.toString())
                        .setAmount(amount)
                        .build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.ALREADY_EXISTS);
                    assertThat(e.getStatus().getDescription())
                            .isEqualTo("transferId " + transferId + " already used with different parameters than"
                                    + " account " + from + " / recipient " + otherTo + " / amount 30.0000");
                });
    }
}
