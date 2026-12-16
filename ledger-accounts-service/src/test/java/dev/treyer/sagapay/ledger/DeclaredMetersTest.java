package dev.treyer.sagapay.ledger;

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
                        "dev.treyer.sagapay.ledger",
                        Vocabulary.read(Path.of("../common"), Path.of("")),
                        Map.of(),
                        List.of(),
                        Mockito::mock))
                .isEmpty();
    }
}
