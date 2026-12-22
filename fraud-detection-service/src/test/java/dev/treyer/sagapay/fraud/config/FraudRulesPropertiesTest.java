package dev.treyer.sagapay.fraud.config;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.fraud.domain.FraudAssessment;
import dev.treyer.sagapay.fraud.domain.FraudDecision;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.domain.FraudRuleSettings;
import dev.treyer.sagapay.fraud.domain.FraudScorer;
import dev.treyer.sagapay.fraud.domain.SenderActivity;
import dev.treyer.sagapay.fraud.domain.TransferToEvaluate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FraudRulesPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Binding.class);

    @EnableConfigurationProperties(FraudRulesProperties.class)
    static class Binding {}

    @Test
    void theDefaultsAreLoadedFromApplicationProperties() {
        runner.run(context -> {
            FraudRuleSettings settings =
                    context.getBean(FraudRulesProperties.class).toSettings();

            assertThat(settings.velocityWeight()).isEqualByComparingTo("0.40");
            assertThat(settings.velocityMaxInWindow()).isEqualTo(5);
            assertThat(settings.newRecipientWeight()).isEqualByComparingTo("0.35");
            assertThat(settings.amountRoundWeight()).isEqualByComparingTo("0.35");
            assertThat(settings.amountRoundThreshold()).isEqualByComparingTo("500");
            assertThat(settings.amountRoundStep()).isEqualByComparingTo("100");
            assertThat(settings.flagThreshold()).isEqualByComparingTo("0.70");
            assertThat(settings.modelVersion()).isEqualTo("rules-v1");
        });
    }

    @Test
    void environmentVariablesOverrideTheDefaults() {
        runner.withSystemProperties(
                        "FRAUD_RULES_VELOCITY_WEIGHT=0.55",
                        "FRAUD_RULES_VELOCITY_MAX_IN_WINDOW=9",
                        "FRAUD_RULES_VELOCITY_WINDOW_SECONDS=600",
                        "FRAUD_RULES_NEW_RECIPIENT_WEIGHT=0.10",
                        "FRAUD_RULES_AMOUNT_ROUND_WEIGHT=0.20",
                        "FRAUD_RULES_AMOUNT_ROUND_THRESHOLD=1000",
                        "FRAUD_RULES_AMOUNT_ROUND_STEP=50",
                        "FRAUD_RULES_FLAG_THRESHOLD=0.50",
                        "FRAUD_RULES_MODEL_VERSION=rules-v2")
                .run(context -> {
                    FraudRuleSettings settings =
                            context.getBean(FraudRulesProperties.class).toSettings();

                    assertThat(settings.velocityWeight()).isEqualByComparingTo("0.55");
                    assertThat(settings.velocityMaxInWindow()).isEqualTo(9);
                    assertThat(context.getBean(FraudRulesProperties.class)
                                    .velocity()
                                    .windowSeconds())
                            .isEqualTo(600);
                    assertThat(settings.newRecipientWeight()).isEqualByComparingTo("0.10");
                    assertThat(settings.amountRoundWeight()).isEqualByComparingTo("0.20");
                    assertThat(settings.amountRoundThreshold()).isEqualByComparingTo("1000");
                    assertThat(settings.amountRoundStep()).isEqualByComparingTo("50");
                    assertThat(settings.flagThreshold()).isEqualByComparingTo("0.50");
                    assertThat(settings.modelVersion()).isEqualTo("rules-v2");
                });
    }

    @Test
    @Tag("M3-S11")
    @DisplayName("Rule settings can be changed without a new build")
    void transfersAreScoredWithTheSettingsOfTheEnvironment() {
        UUID stranger = UUID.randomUUID();
        SenderActivity threeTransfersInTheWindow = new SenderActivity(3, Set.of());

        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(FraudRulesConfig.class)
                .withSystemProperties(
                        "FRAUD_RULES_VELOCITY_WEIGHT=0.10",
                        "FRAUD_RULES_VELOCITY_MAX_IN_WINDOW=2",
                        "FRAUD_RULES_NEW_RECIPIENT_WEIGHT=0.20",
                        "FRAUD_RULES_AMOUNT_ROUND_WEIGHT=0.30",
                        "FRAUD_RULES_AMOUNT_ROUND_THRESHOLD=1000",
                        "FRAUD_RULES_AMOUNT_ROUND_STEP=500",
                        "FRAUD_RULES_FLAG_THRESHOLD=0.55",
                        "FRAUD_RULES_MODEL_VERSION=rules-v2")
                .run(context -> {
                    FraudScorer scorer = context.getBean(FraudScorer.class);

                    FraudAssessment large = scorer.evaluate(
                            new TransferToEvaluate(stranger, Money.newInstance("1500.00", "EUR")),
                            threeTransfersInTheWindow);
                    FraudAssessment belowTheRoundThreshold = scorer.evaluate(
                            new TransferToEvaluate(stranger, Money.newInstance("600.00", "EUR")),
                            threeTransfersInTheWindow);

                    assertThat(large.score()).isEqualByComparingTo("0.60");
                    assertThat(large.decision()).isEqualTo(FraudDecision.FLAGGED);
                    assertThat(large.reasons())
                            .containsExactly(FraudRule.VELOCITY, FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND);
                    assertThat(large.modelVersion()).isEqualTo("rules-v2");
                    assertThat(belowTheRoundThreshold.score()).isEqualByComparingTo("0.30");
                    assertThat(belowTheRoundThreshold.decision()).isEqualTo(FraudDecision.CLEARED);
                    assertThat(belowTheRoundThreshold.reasons())
                            .containsExactly(FraudRule.VELOCITY, FraudRule.NEW_RECIPIENT);
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "fraud.rules.velocity.weight=-0.01",
                "fraud.rules.velocity.max-in-window=-1",
                "fraud.rules.velocity.window-seconds=0",
                "fraud.rules.new-recipient.weight=-0.01",
                "fraud.rules.new-recipient.memory-seconds=0",
                "fraud.rules.amount-round.weight=-0.01",
                "fraud.rules.amount-round.threshold=-1",
                "fraud.rules.amount-round.step=0",
                "fraud.rules.flag-threshold=-0.01",
                "fraud.rules.flag-threshold=1.01",
                "fraud.rules.model-version="
            })
    void aValueOutOfBoundsStopsTheStart(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"fraud.rules.flag-threshold=0", "fraud.rules.flag-threshold=1"})
    void theBoundsOfTheFlagThresholdAreAccepted(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasNotFailed());
    }
}
