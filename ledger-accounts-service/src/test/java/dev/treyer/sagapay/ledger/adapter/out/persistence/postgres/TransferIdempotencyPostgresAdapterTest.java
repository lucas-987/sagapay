package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.TestcontainersConfiguration;
import dev.treyer.sagapay.ledger.application.port.out.PostingIdempotencyPort;
import dev.treyer.sagapay.ledger.application.port.out.ReservationIdempotencyPort;
import dev.treyer.sagapay.ledger.domain.PostingIdempotencyRecord;
import dev.treyer.sagapay.ledger.domain.ReservationIdempotencyRecord;
import dev.treyer.sagapay.ledger.domain.ReservationResult;
import dev.treyer.sagapay.ledger.domain.TransferRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.exc.InvalidFormatException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The stored format is written out here: records already in a database must stay readable. */
@DataJpaTest
@Import({TestcontainersConfiguration.class, TransferIdempotencyPostgresAdapter.class})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
class TransferIdempotencyPostgresAdapterTest {

    private static final UUID FROM = UUID.fromString("00000000-0000-4000-a000-000000000001");
    private static final UUID TO = UUID.fromString("00000000-0000-4000-a000-000000000002");
    private static final UUID RESERVATION = UUID.fromString("00000000-0000-4000-a000-000000000003");
    private static final Instant EXPIRES_AT = Instant.parse("2026-03-01T10:15:30.123456Z");
    private static final BigDecimal AMOUNT = new BigDecimal("30.0000");

    private static final String ACCEPTED_JSON = "{\"status\":\"OK\","
            + "\"reservationId\":\"00000000-0000-4000-a000-000000000003\","
            + "\"expiresAt\":\"2026-03-01T10:15:30.123456Z\","
            + "\"fromAccountId\":\"00000000-0000-4000-a000-000000000001\","
            + "\"toAccountId\":\"00000000-0000-4000-a000-000000000002\","
            + "\"amount\":30.0000}";

    private static final String REFUSED_JSON = "{\"status\":\"INSUFFICIENT_FUNDS\","
            + "\"reservationId\":null,"
            + "\"expiresAt\":null,"
            + "\"fromAccountId\":\"00000000-0000-4000-a000-000000000001\","
            + "\"toAccountId\":\"00000000-0000-4000-a000-000000000002\","
            + "\"amount\":30.0000}";

    private static final String POSTED_JSON = "{\"posted\":true,"
            + "\"fromAccountId\":\"00000000-0000-4000-a000-000000000001\","
            + "\"toAccountId\":\"00000000-0000-4000-a000-000000000002\","
            + "\"amount\":30.0000}";

    @Autowired
    private ReservationIdempotencyPort reservationIdempotency;

    @Autowired
    private PostingIdempotencyPort postingIdempotency;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final String transferId = UUID.randomUUID().toString();

    private ReservationIdempotencyRecord reservation(ReservationResult result) {
        return new ReservationIdempotencyRecord(transferId, new TransferRequest(FROM, TO, AMOUNT), result);
    }

    private ReservationIdempotencyRecord accepted() {
        return reservation(new ReservationResult.Ok(RESERVATION, EXPIRES_AT));
    }

    private PostingIdempotencyRecord posting() {
        return new PostingIdempotencyRecord(transferId, new TransferRequest(FROM, TO, AMOUNT));
    }

    private String storedJson(String operation) {
        return jdbcTemplate.queryForObject(
                "select result_json from transfer_idempotency where transfer_id = ? and operation = ?",
                String.class,
                transferId,
                operation);
    }

    private void store(String operation, String json) {
        jdbcTemplate.update(
                "insert into transfer_idempotency (transfer_id, operation, result_json) values (?, ?, ?)",
                transferId,
                operation,
                json);
    }

    @Test
    void writesAnAcceptedReservation() {
        assertThat(reservationIdempotency.tryRegister(accepted())).isTrue();

        assertThat(storedJson("RESERVE")).isEqualTo(ACCEPTED_JSON);
    }

    @Test
    void writesARefusedReservation() {
        assertThat(reservationIdempotency.tryRegister(reservation(new ReservationResult.InsufficientFunds())))
                .isTrue();

        assertThat(storedJson("RESERVE")).isEqualTo(REFUSED_JSON);
    }

    @Test
    void writesAPost() {
        assertThat(postingIdempotency.tryRegister(posting())).isTrue();

        assertThat(storedJson("POST")).isEqualTo(POSTED_JSON);
    }

    @Test
    void readsAnAcceptedReservation() {
        store("RESERVE", ACCEPTED_JSON);

        assertThat(reservationIdempotency.findReservationRecordOfTransfer(transferId))
                .contains(accepted());
    }

    @Test
    void readsARefusedReservation() {
        store("RESERVE", REFUSED_JSON);

        assertThat(reservationIdempotency.findReservationRecordOfTransfer(transferId))
                .contains(reservation(new ReservationResult.InsufficientFunds()));
    }

    @Test
    void readsAPost() {
        store("POST", POSTED_JSON);

        assertThat(postingIdempotency.findPostingRecordOfTransfer(transferId)).contains(posting());
    }

    @Test
    void refusesAReservationStatusItDoesNotKnow() {
        store(
                "RESERVE",
                "{\"status\":\"PENDING\","
                        + "\"reservationId\":\"00000000-0000-4000-a000-000000000003\","
                        + "\"expiresAt\":\"2026-03-01T10:15:30.123456Z\","
                        + "\"fromAccountId\":\"00000000-0000-4000-a000-000000000001\","
                        + "\"toAccountId\":\"00000000-0000-4000-a000-000000000002\","
                        + "\"amount\":30.0000}");

        assertThatThrownBy(() -> reservationIdempotency.findReservationRecordOfTransfer(transferId))
                .isExactlyInstanceOf(InvalidFormatException.class)
                .hasMessageContaining("PENDING");
    }

    @Test
    void keepsTheFirstRecordOfATransfer() {
        reservationIdempotency.tryRegister(accepted());

        assertThat(reservationIdempotency.tryRegister(reservation(new ReservationResult.InsufficientFunds())))
                .isFalse();
        assertThat(storedJson("RESERVE")).isEqualTo(ACCEPTED_JSON);
    }

    @Test
    void keepsTheReservationAndThePostOfATransferApart() {
        reservationIdempotency.tryRegister(accepted());

        assertThat(postingIdempotency.findPostingRecordOfTransfer(transferId)).isEmpty();
        assertThat(postingIdempotency.tryRegister(posting())).isTrue();
    }

    @Test
    void findsNothingForAnUnknownTransfer() {
        assertThat(reservationIdempotency.findReservationRecordOfTransfer(transferId))
                .isEmpty();
        assertThat(postingIdempotency.findPostingRecordOfTransfer(transferId)).isEmpty();
    }
}
