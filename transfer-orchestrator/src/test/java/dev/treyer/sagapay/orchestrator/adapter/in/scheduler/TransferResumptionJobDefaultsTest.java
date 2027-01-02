package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class TransferResumptionJobDefaultsTest {

    @Test
    void theResumptionIntervalDefaultsToFiveSeconds() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .run(context -> assertThat(context.getEnvironment().getProperty("saga.resumption.interval-ms"))
                        .isEqualTo("5000"));
    }
}
