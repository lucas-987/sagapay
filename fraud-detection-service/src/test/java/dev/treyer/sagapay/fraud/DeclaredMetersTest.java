package dev.treyer.sagapay.fraud;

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
                        "dev.treyer.sagapay.fraud",
                        Vocabulary.read(Path.of("../common"), Path.of("")),
                        Map.of(
                                "outbox.oldest.unpublished.age", ExpectedMeter.measuredIn("seconds", "outbox"),
                                "outbox.quarantined.keys", ExpectedMeter.withoutUnit("outbox")),
                        List.of("adapter.out.outbox.FraudResultOutboxMetrics"),
                        Mockito::mock))
                .isEmpty();
    }
}
