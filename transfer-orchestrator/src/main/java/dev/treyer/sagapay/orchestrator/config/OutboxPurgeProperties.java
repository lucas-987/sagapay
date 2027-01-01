package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.orchestrator.application.service.TransferEventPurgeSettings;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

@Validated
@ConfigurationProperties(prefix = "outbox.purge")
public record OutboxPurgeProperties(
        // A value written without a unit is in days, not in the milliseconds Spring assumes, which
        // would delete nearly every row.
        @NotNull @DurationMin(nanos = 1) @DurationUnit(ChronoUnit.DAYS)
        Duration retention,

        @Positive int batchSize) {

    public TransferEventPurgeSettings toSettings() {
        return new TransferEventPurgeSettings(retention, batchSize);
    }
}
