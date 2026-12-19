package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersQuery.Direction;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferPageSizeOutOfBoundsException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerFundsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutgoingTransferEventPublishingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferResumptionTracingPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferSagaStepStorePort;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** The bounds are refused before any port is read, so the ports are mocks. */
class TransferSagaServiceBoundsTest {

    private static final UUID USER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");

    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final TransferSagaService service = new TransferSagaService(
            mock(TransferInitiationPort.class),
            transferLookup,
            mock(TransferBacklogPort.class),
            mock(TransferSagaStepStorePort.class),
            mock(OutgoingTransferEventPublishingPort.class),
            mock(LedgerFundsPort.class),
            mock(TransferSagaTransitionWriter.class),
            mock(TransferMetricsPort.class),
            mock(TransferResumptionTracingPort.class),
            Clock.systemUTC(),
            new TransferSagaSettings(5000, 10000, 120000, 5000, 100, 100),
            "code");

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, ListTransfersQuery.LIST_TRANSFERS_MAX_LIMIT + 1})
    void listTransfersRefusesALimitOutOfBounds(int limit) {
        assertThatThrownBy(() -> service.listTransfers(USER_ID, Direction.ALL, null, null, limit))
                .isInstanceOf(TransferPageSizeOutOfBoundsException.class)
                .hasMessage("limit must be between 1 and 200, was " + limit);
        verifyNoInteractions(transferLookup);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, ListTransfersQuery.LIST_TRANSFERS_MAX_LIMIT})
    void listTransfersReadsOneRowMoreThanALimitWithinBounds(int limit) {
        assertThat(service.listTransfers(USER_ID, Direction.ALL, null, null, limit)
                        .items())
                .isEmpty();
        verify(transferLookup).listPageForUser(USER_ID, true, true, null, null, null, limit + 1);
    }
}
