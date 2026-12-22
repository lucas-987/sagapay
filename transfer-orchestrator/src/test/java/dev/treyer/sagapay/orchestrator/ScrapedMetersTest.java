package dev.treyer.sagapay.orchestrator;

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMetrics
class ScrapedMetersTest {

    @Autowired
    private PrometheusMeterRegistry registry;

    @Test
    void everyMeterSaysWhichServiceItComesFrom() {
        assertThat(registry.getMeters())
                .extracting(meter -> meter.getId().getTag("application"))
                .containsOnly("transfer-orchestrator");
    }

    @Test
    void theScrapeNamesTheMetersOfTheServiceAsViewsAndAlertsReadThem() {
        assertThat(registry.scrape()
                        .lines()
                        .filter(line -> line.startsWith("confirmation_")
                                || line.startsWith("outbox_")
                                || line.startsWith("transfer_settled")
                                || line.startsWith("transfer_unsettled"))
                        // The value of a sample depends on the run.
                        .map(line -> line.substring(0, line.lastIndexOf(' '))))
                .containsExactlyInAnyOrder(
                        "confirmation_window_shortened_total{application=\"transfer-orchestrator\"}",
                        "outbox_oldest_unpublished_age_seconds{application=\"transfer-orchestrator\",outbox=\"transfer-events\"}",
                        "outbox_quarantined_keys{application=\"transfer-orchestrator\",outbox=\"transfer-events\"}",
                        "transfer_settled_total{application=\"transfer-orchestrator\",outcome=\"failed\"}",
                        "transfer_settled_total{application=\"transfer-orchestrator\",outcome=\"posted\"}",
                        "transfer_unsettled{application=\"transfer-orchestrator\",status=\"blocked\"}",
                        "transfer_unsettled{application=\"transfer-orchestrator\",status=\"cleared\"}",
                        "transfer_unsettled{application=\"transfer-orchestrator\",status=\"initiated\"}",
                        "transfer_unsettled{application=\"transfer-orchestrator\",status=\"screening\"}");
    }
}
