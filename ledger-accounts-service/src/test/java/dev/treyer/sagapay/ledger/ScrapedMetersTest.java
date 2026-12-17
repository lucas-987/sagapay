package dev.treyer.sagapay.ledger;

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
                .containsOnly("ledger-accounts-service");
    }

    @Test
    void theScrapeNamesTheMetersOfTheServiceAsViewsAndAlertsReadThem() {
        assertThat(registry.scrape()
                        .lines()
                        .filter(line -> line.startsWith("balance_"))
                        // The value of a sample depends on the run.
                        .map(line -> line.substring(0, line.lastIndexOf(' '))))
                .containsExactly("balance_accounts{application=\"ledger-accounts-service\"}");
    }
}
