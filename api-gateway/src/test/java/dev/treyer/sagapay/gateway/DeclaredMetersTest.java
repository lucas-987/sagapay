package dev.treyer.sagapay.gateway;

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
                        "dev.treyer.sagapay.gateway",
                        Vocabulary.readShared(Path.of("../common")),
                        Map.of("ratelimit.check.skipped", ExpectedMeter.withoutUnit()),
                        List.of("filter.UserLimitAvailability"),
                        Mockito::mock))
                .isEmpty();
    }
}
