package dev.treyer.sagapay.orchestrator.config;

import dev.treyer.sagapay.orchestrator.TestcontainersConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class CircuitBreakerLoggingConfigTest {

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"ledger", "added-after-startup"})
    void aBreakerThatChangesStateIsLoggedAsAWarning(String breaker, CapturedOutput output) {
        circuitBreakers.circuitBreaker(breaker).reset();
        // The reset may have logged a change of its own, already captured.
        int writtenBefore = output.getOut().length();

        circuitBreakers.circuitBreaker(breaker).transitionToOpenState();
        String written = output.getOut().substring(writtenBefore);
        // The context is shared with other tests, which expect a closed ledger breaker.
        circuitBreakers.circuitBreaker(breaker).reset();
        if (!"ledger".equals(breaker)) {
            circuitBreakers.remove(breaker);
        }

        List<JsonNode> changes = written.lines()
                .filter(line -> line.startsWith("{"))
                .map(line -> JsonMapper.builder().build().readTree(line))
                .filter(line -> line.path("message").asString().equals("circuit breaker state changed"))
                .toList();
        assertThat(changes).singleElement().satisfies(line -> {
            assertThat(line.path("level").asString()).isEqualTo("WARN");
            assertThat(line.path("circuit_breaker.name").asString()).isEqualTo(breaker);
            assertThat(line.path("circuit_breaker.state.from").asString()).isEqualTo("CLOSED");
            assertThat(line.path("circuit_breaker.state.to").asString()).isEqualTo("OPEN");
        });
    }
}
