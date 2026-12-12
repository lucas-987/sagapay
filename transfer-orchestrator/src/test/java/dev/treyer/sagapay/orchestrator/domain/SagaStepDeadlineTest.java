package dev.treyer.sagapay.orchestrator.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SagaStepDeadlineTest {

    private static final UUID TRANSFER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");
    private static final Instant OPENED_AT = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void theScreeningDeadlineIsTheOpeningTimePlusTheTimeout() {
        assertThat(SagaStep.Screen.Opened.withTimeout(TRANSFER_ID, OPENED_AT, Duration.ofMillis(2500)))
                .isEqualTo(
                        new SagaStep.Screen.Opened(TRANSFER_ID, OPENED_AT, Instant.parse("2026-12-01T10:00:02.500Z")));
    }

    @Test
    void aScreeningOfZeroTimeoutEndsAtItsOpeningTime() {
        assertThat(SagaStep.Screen.Opened.withTimeout(TRANSFER_ID, OPENED_AT, Duration.ZERO))
                .isEqualTo(new SagaStep.Screen.Opened(TRANSFER_ID, OPENED_AT, OPENED_AT));
    }

    @Test
    void aScreeningWithoutTimeoutIsRefused() {
        assertThatThrownBy(() -> SagaStep.Screen.Opened.withTimeout(TRANSFER_ID, OPENED_AT, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("timeout");
    }

    @Test
    void aScreeningWithoutOpeningTimeIsRefused() {
        assertThatThrownBy(() -> SagaStep.Screen.Opened.withTimeout(TRANSFER_ID, null, Duration.ofSeconds(1)))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("openedAt");
    }

    @ParameterizedTest(name = "at {0} the confirmation has expired: {1}")
    @CsvSource({
        "2026-12-01T10:01:59.999Z, false",
        "2026-12-01T10:02:00Z, false",
        "2026-12-01T10:02:00.001Z, true",
    })
    void theConfirmationExpiresOnceItsDeadlineIsPast(Instant now, boolean expected) {
        SagaStep.Confirm.Opened confirmation = new SagaStep.Confirm.Opened(
                TRANSFER_ID,
                OPENED_AT,
                Instant.parse("2026-12-01T10:02:00Z"),
                new BigDecimal("0.9000"),
                List.of("VELOCITY"));

        assertThat(confirmation.isPastDeadline(now)).isEqualTo(expected);
    }
}
