package dev.treyer.sagapay.orchestrator.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransferSagaSettingsTest {

    private static TransferSagaSettings settings(long claimDurationMs, long ledgerCallDeadlineMs) {
        return new TransferSagaSettings(5000, 10000, 120000, 5000, 100, 100, 8, claimDurationMs, ledgerCallDeadlineMs);
    }

    @ParameterizedTest(name = "a claim of {0} ms with calls of {1} ms takes {2} transfers")
    @CsvSource({"30000, 500, 100", "30000, 5000, 40", "30000, 4000, 48", "10000, 5000, 8"})
    void aClaimTakesNoMoreThanCanBeResumedBeforeItExpires(
            long claimDurationMs, long ledgerCallDeadlineMs, int claimSize) {
        assertThat(settings(claimDurationMs, ledgerCallDeadlineMs).computeResumptionClaimSize())
                .isEqualTo(claimSize);
    }

    @Test
    void aClaimTooShortForTwoLedgerCallsFailsTheStart() {
        assertThatThrownBy(() -> settings(9999, 5000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("saga.resumption.claim-duration-ms must be at least twice ledger.grpc.deadline-ms");
    }
}
