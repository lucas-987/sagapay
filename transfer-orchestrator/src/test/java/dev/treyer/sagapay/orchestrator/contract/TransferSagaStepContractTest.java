package dev.treyer.sagapay.orchestrator.contract;

import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepName;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStepOutcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The REST adapter maps a step by name: a value the contract lacks would fail at runtime. */
class TransferSagaStepContractTest {

    @ParameterizedTest
    @EnumSource(TransferSagaStepName.class)
    void everyStepHasItsValueInTheContract(TransferSagaStepName name) {
        assertThat(dev.treyer.sagapay.transfer.model.TransferStepName.valueOf(name.name())
                        .getValue())
                .isEqualTo(name.name());
    }

    @ParameterizedTest
    @EnumSource(TransferSagaStepOutcome.class)
    void everyOutcomeHasItsValueInTheContract(TransferSagaStepOutcome outcome) {
        assertThat(dev.treyer.sagapay.transfer.model.TransferStepOutcome.valueOf(outcome.name())
                        .getValue())
                .isEqualTo(outcome.name());
    }
}
