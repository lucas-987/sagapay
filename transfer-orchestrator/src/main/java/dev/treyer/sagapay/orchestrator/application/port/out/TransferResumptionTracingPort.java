package dev.treyer.sagapay.orchestrator.application.port.out;

import java.util.UUID;

public interface TransferResumptionTracingPort {

    /**
     * Runs the resumption of one transfer in a trace of its own, apart from the trace of the run that
     * resumes many: the log lines it writes belong to that trace. An exception leaving the resumption
     * marks the trace as failed and is thrown again.
     */
    void resumeInOwnTrace(UUID transferId, Runnable resumption);
}
