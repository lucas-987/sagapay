package dev.treyer.sagapay.common.event;

import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CloudEventHeadersTest {

    @Test
    void namesAnEventAfterItsRecordAndTheVersionOfItsNamespace() {
        assertThat(CloudEventHeaders.getEventType(FundsReserved.getClassSchema()))
                .isEqualTo("FundsReserved.v1");
        assertThat(CloudEventHeaders.getEventType(TransferCleared.getClassSchema()))
                .isEqualTo("TransferCleared.v1");
    }

    @Test
    void findsTheLastValueOfAHeader() {
        RecordHeaders headers = new RecordHeaders();
        headers.add("ce_type", "first".getBytes(StandardCharsets.UTF_8));
        headers.add("ce_type", "last".getBytes(StandardCharsets.UTF_8));

        assertThat(CloudEventHeaders.findHeaderValue(headers, "ce_type")).contains("last");
    }

    @Test
    void findsNoValueForAHeaderAbsentOrEmptied() {
        RecordHeaders headers = new RecordHeaders();
        headers.add("ce_id", null);

        assertThat(CloudEventHeaders.findHeaderValue(headers, "ce_type")).isEmpty();
        assertThat(CloudEventHeaders.findHeaderValue(headers, "ce_id")).isEmpty();
    }
}
