package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.fraud.application.service.FraudResultPurgeSettings;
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

    public FraudResultPurgeSettings toSettings() {
        return new FraudResultPurgeSettings(retention, batchSize);
    }
}
