package dev.treyer.sagapay.fraud;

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
                .containsOnly("fraud-detection-service");
    }

    @Test
    void theScrapeNamesTheMetersOfTheServiceAsViewsAndAlertsReadThem() {
        assertThat(registry.scrape()
                        .lines()
                        .filter(line -> line.startsWith("outbox_"))
                        // The value of a sample depends on the run.
                        .map(line -> line.substring(0, line.lastIndexOf(' '))))
                .containsExactlyInAnyOrder(
                        "outbox_oldest_unpublished_age_seconds{application=\"fraud-detection-service\",outbox=\"fraud-results\"}",
                        "outbox_quarantined_keys{application=\"fraud-detection-service\",outbox=\"fraud-results\"}");
    }
}
