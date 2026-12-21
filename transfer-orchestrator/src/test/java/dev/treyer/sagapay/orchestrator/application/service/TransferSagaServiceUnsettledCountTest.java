package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferResumptionTracingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The query only reads the backlog, so the ports are mocks. */
class TransferSagaServiceUnsettledCountTest {

    private final TransferBacklogPort transferBacklog = mock(TransferBacklogPort.class);
    private final TransferSagaService service = new TransferSagaService(
            mock(TransferInitiationPort.class),
            mock(TransferLookupPort.class),
            transferBacklog,
            mock(TransferSagaStepStorePort.class),
            mock(OutgoingTransferEventPublishingPort.class),
            mock(LedgerFundsPort.class),
            mock(TransferSagaTransitionWriter.class),
            mock(TransferMetricsPort.class),
            mock(TransferResumptionTracingPort.class),
            Clock.systemUTC(),
            new TransferSagaSettings(5000, 10000, 120000, 5000, 100, 100),
            "code");

    @Test
    void theUnsettledCountsAreTheBacklogs() {
        when(transferBacklog.computeUnsettledTransferCountByStatus())
                .thenReturn(Map.of(TransferStatus.SCREENING, 3L, TransferStatus.CLEARED, 1L));

        assertThat(service.computeUnsettledTransferCountByStatus())
                .isEqualTo(Map.of(TransferStatus.SCREENING, 3L, TransferStatus.CLEARED, 1L));
    }
}
