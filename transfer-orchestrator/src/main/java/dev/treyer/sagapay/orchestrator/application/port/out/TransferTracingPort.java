package dev.treyer.sagapay.orchestrator.application.port.out;

import java.util.UUID;

public interface TransferTracingPort {

    /**
     * Runs a follow-up of one transfer in a trace of its own, apart from the trace of the run that
     * follows up many: the log lines it writes belong to that trace. An exception leaving the
     * follow-up marks the trace as failed and is thrown again.
     */
    void runInOwnTrace(TransferFollowUp followUp, UUID transferId, Runnable action);
}
