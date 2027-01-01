package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.orchestrator.application.service.TransferSagaSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Bound at startup, so that a wrong value stops the service instead of stalling its sagas. */
@Validated
@ConfigurationProperties(prefix = "saga")
public record TransferSagaProperties(
        @NotNull @Valid Resumption resumption,
        @NotNull @Valid Expiry expiry,
        @NotNull @Valid Screening screening,
        @NotNull @Valid Confirmation confirmation) {

    public record Resumption(
            @PositiveOrZero long gracePeriodMs,
            @Positive long intervalMs,
            @Min(1) int batchSize,
            @Min(1) int maxParallelLedgerCalls,
            @Positive long claimDurationMs) {}

    public record Expiry(@Positive long intervalMs, @Min(1) int batchSize) {}

    public record Screening(@Positive long timeoutMs) {}

    public record Confirmation(
            @Positive long windowMs, @PositiveOrZero long reservationMarginMs) {}

    public TransferSagaSettings computeSettings(long ledgerCallDeadlineMs) {
        return new TransferSagaSettings(
                resumption.gracePeriodMs(),
                screening.timeoutMs(),
                confirmation.windowMs(),
                confirmation.reservationMarginMs(),
                expiry.batchSize(),
                resumption.batchSize(),
                resumption.maxParallelLedgerCalls(),
                resumption.claimDurationMs(),
                ledgerCallDeadlineMs);
    }
}
