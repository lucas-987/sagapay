package dev.treyer.sagapay.fraud.application.service;

import dev.treyer.sagapay.fraud.application.port.out.FraudResultOutboxPort;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FraudResultPurgeServiceTest {

    private final FraudResultOutboxPort fraudResultOutbox = mock(FraudResultOutboxPort.class);

    @Test
    void oneBatchOfWhatIsOlderThanTheRetentionPeriodIsPurged() {
        when(fraudResultOutbox.purgeFraudResults(Instant.parse("2026-12-17T12:00:00Z"), 100))
                .thenReturn(7);
        var service = new FraudResultPurgeService(
                fraudResultOutbox,
                Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC),
                new FraudResultPurgeSettings(Duration.ofDays(3), 100));

        assertThat(service.purgeExpiredFraudResults()).isEqualTo(7);
    }
}
