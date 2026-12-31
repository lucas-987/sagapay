package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.application.service.TransferSagaService;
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
@SpringBootTest(properties = "outbox.max-payload-bytes=16")
class TransferEventPayloadTooLargeTest {

    @Autowired
    private TransferSagaService transferSagaService;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("An event over the size limit fails the transaction: neither the transfer nor the event is stored")
    void anEventTooLargeStoresNeitherTheChangeNorTheEvent() {
        UUID sender = UUID.randomUUID();
        Integer eventsBefore = jdbc.queryForObject("select count(*) from outbox", Integer.class);

        assertThatThrownBy(() -> transferSagaService.initiateTransfer(
                        sender,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Money.newInstance("80.00", "EUR"),
                        UUID.randomUUID(),
                        null))
                .isInstanceOf(TransferEventPayloadTooLargeException.class)
                // The prefix of the schema, three identifiers of 36 characters, the amount and the currency.
                .hasMessage("TransferInitiated.v1 is 128 bytes long, over the limit of 16");

        assertThat(jdbc.queryForObject("select count(*) from transfers where sender_id = ?", Integer.class, sender))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from outbox", Integer.class))
                .isEqualTo(eventsBefore);
    }
}
