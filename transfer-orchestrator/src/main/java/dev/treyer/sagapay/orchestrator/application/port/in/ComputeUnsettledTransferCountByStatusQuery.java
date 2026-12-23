package dev.treyer.sagapay.orchestrator.application.port.in;

import dev.treyer.sagapay.orchestrator.domain.TransferStatus;

import java.util.Map;

/** How many transfers wait in each state they leave by settling; a state with none is absent. */
public interface ComputeUnsettledTransferCountByStatusQuery {
    Map<TransferStatus, Long> computeUnsettledTransferCountByStatus();
}
