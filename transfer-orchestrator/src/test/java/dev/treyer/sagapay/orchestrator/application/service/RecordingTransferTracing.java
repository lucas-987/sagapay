package dev.treyer.sagapay.orchestrator.application.service;

import dev.treyer.sagapay.orchestrator.application.port.out.TransferFollowUp;
import dev.treyer.sagapay.orchestrator.application.port.out.TransferTracingPort;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Runs follow-ups as the real adapter does, and records in order what was done to its trace. */
final class RecordingTransferTracing implements TransferTracingPort {

    private final List<String> events = new ArrayList<>();

    List<String> events() {
        return List.copyOf(events);
    }

    @Override
    public void runInOwnTrace(TransferFollowUp followUp, UUID transferId, Runnable action) {
        events.add("opened " + followUp + " " + transferId);
        try {
            action.run();
        } catch (RuntimeException e) {
            events.add("failed " + transferId + " by " + e.getClass().getSimpleName());
            throw e;
        } finally {
            events.add("closed " + transferId);
        }
    }
}
