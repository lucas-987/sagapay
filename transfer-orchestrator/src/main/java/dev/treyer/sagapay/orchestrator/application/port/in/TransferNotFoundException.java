package dev.treyer.sagapay.orchestrator.application.port.in;

import java.util.UUID;

public class TransferNotFoundException extends RuntimeException {

    public TransferNotFoundException(UUID transferId) {
        super("unknown transfer " + transferId);
    }
}
