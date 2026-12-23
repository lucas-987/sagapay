package dev.treyer.sagapay.orchestrator.adapter.out.metrics.micrometer;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TransferMetricsMicrometerAdapterTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final TransferMetricsMicrometerAdapter adapter = new TransferMetricsMicrometerAdapter(registry);

    private double settled(String outcome) {
        return registry.get("transfer.settled")
                .tag("outcome", outcome)
                .counter()
                .count();
    }

    @Test
    void bothOutcomesAreMeasuredFromTheStartSoTheScrapeShowsThemBeforeTheFirstSettlement() {
        assertThat(settled("posted")).isZero();
        assertThat(settled("failed")).isZero();
    }

    @Test
    void aPostedTransferAddsOneToThePostedOutcomeOnly() {
        adapter.markTransferPosted();

        assertThat(settled("posted")).isEqualTo(1);
        assertThat(settled("failed")).isZero();
    }

    @Test
    void aFailedTransferAddsOneToTheFailedOutcomeOnly() {
        adapter.markTransferFailed();
        adapter.markTransferFailed();

        assertThat(settled("failed")).isEqualTo(2);
        assertThat(settled("posted")).isZero();
    }

    @Test
    void aShortenedConfirmationWindowAddsOneToItsCounter() {
        adapter.markConfirmationWindowShortened();

        assertThat(registry.get("confirmation.window.shortened").counter().count())
                .isEqualTo(1);
    }
}
