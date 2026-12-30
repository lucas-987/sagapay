package dev.treyer.sagapay.fraud.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.fraud.TestcontainersConfiguration;
import dev.treyer.sagapay.fraud.application.port.in.EvaluateTransferUseCase;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "outbox.max-payload-bytes=20")
class FraudResultPayloadTooLargeTest {

    @Autowired
    private EvaluateTransferUseCase evaluation;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName(
            "A result over the size limit fails the evaluation: neither case, processed event nor result is stored")
    void anEventTooLargeFailsTheWholeEvaluation() {
        TransferWithReservedFunds transfer = new TransferWithReservedFunds(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Money.newInstance("500.00", "EUR"));

        assertThatThrownBy(() -> evaluation.evaluateTransfer(transfer))
                .isExactlyInstanceOf(FraudResultPayloadTooLargeException.class)
                .hasMessage("TransferFlagged.v1 is 108 bytes long, over the limit of 20");
        assertThat(jdbc.queryForObject("select count(*) from fraud_cases", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from processed_events", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from outbox", Integer.class))
                .isZero();
    }
}
