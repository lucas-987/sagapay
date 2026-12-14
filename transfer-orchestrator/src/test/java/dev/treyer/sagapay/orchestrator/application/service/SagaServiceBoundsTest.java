package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersUseCase.Direction;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferPageSizeOutOfBoundsException;
import dev.treyer.sagapay.orchestrator.application.port.out.LedgerPort;
import dev.treyer.sagapay.orchestrator.application.port.out.OutboxPort;
import dev.treyer.sagapay.orchestrator.application.port.out.SagaMetricsPort;
import dev.treyer.sagapay.orchestrator.application.port.out.SagaStepPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferBacklogPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferInitiationPort;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferLookupPort;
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
class SagaServiceBoundsTest {

    private static final UUID USER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003");

    private final TransferLookupPort transferLookup = mock(TransferLookupPort.class);
    private final SagaService service = new SagaService(
            mock(TransferInitiationPort.class),
            transferLookup,
            mock(TransferBacklogPort.class),
            mock(SagaStepPort.class),
            mock(OutboxPort.class),
            mock(LedgerPort.class),
            mock(SagaTransitionWriter.class),
            mock(SagaMetricsPort.class),
            Clock.systemUTC(),
            new SagaSettings(5000, 10000, 120000, 5000, 100, 100),
            "code");

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, ListTransfersUseCase.LIST_TRANSFERS_MAX_LIMIT + 1})
    void listTransfersRefusesALimitOutOfBounds(int limit) {
        assertThatThrownBy(() -> service.listTransfers(USER_ID, Direction.ALL, null, null, limit))
                .isInstanceOf(TransferPageSizeOutOfBoundsException.class)
                .hasMessage("limit must be between 1 and 200, was " + limit);
        verifyNoInteractions(transferLookup);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, ListTransfersUseCase.LIST_TRANSFERS_MAX_LIMIT})
    void listTransfersReadsOneRowMoreThanALimitWithinBounds(int limit) {
        assertThat(service.listTransfers(USER_ID, Direction.ALL, null, null, limit)
                        .items())
                .isEmpty();
        verify(transferLookup).listPageForUser(USER_ID, true, true, null, null, null, limit + 1);
    }
}
