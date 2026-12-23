package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.buildrules.metrics.ExpectedMeter;
import dev.treyer.sagapay.buildrules.metrics.MeterRules;
import dev.treyer.sagapay.buildrules.naming.Vocabulary;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DeclaredMetersTest {

    @Test
    void theMetersOfTheServiceFollowTheRules() {
        assertThat(MeterRules.listBreaches(
                        "dev.treyer.sagapay.orchestrator",
                        Vocabulary.read(Path.of("../common"), Path.of("")),
                        Map.of(
                                "confirmation.window.shortened", ExpectedMeter.withoutUnit(),
                                "outbox.oldest.unpublished.age", ExpectedMeter.measuredIn("seconds", "outbox"),
                                "outbox.quarantined.keys", ExpectedMeter.withoutUnit("outbox"),
                                "transfer.settled", ExpectedMeter.withoutUnit("outcome"),
                                "transfer.unsettled", ExpectedMeter.withoutUnit("status")),
                        List.of(
                                "adapter.out.metrics.micrometer.TransferMetricsMicrometerAdapter",
                                "adapter.in.metrics.micrometer.TransferBacklogMetricsMicrometerAdapter",
                                "adapter.out.outbox.TransferEventOutboxMetrics"),
                        Mockito::mock))
                .isEmpty();
    }
}
