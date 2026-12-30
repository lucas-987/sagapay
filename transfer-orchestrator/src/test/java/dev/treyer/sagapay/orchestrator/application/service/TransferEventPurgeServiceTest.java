package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferEventOutboxPort;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TransferEventPurgeServiceTest {

    private final TransferEventOutboxPort transferEventOutbox = mock(TransferEventOutboxPort.class);

    @Test
    void oneBatchOfWhatIsOlderThanTheRetentionPeriodIsPurged() {
        when(transferEventOutbox.purgeTransferEvents(Instant.parse("2026-12-17T12:00:00Z"), 100))
                .thenReturn(7);
        var service = new TransferEventPurgeService(
                transferEventOutbox,
                Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC),
                new TransferEventPurgeSettings(Duration.ofDays(3), 100));

        assertThat(service.purgeExpiredTransferEvents()).isEqualTo(7);
    }
}
