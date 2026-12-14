package dev.treyer.sagapay.orchestrator.domain;

import java.util.UUID;

public class ConfirmationExpiredException extends RuntimeException {

    public ConfirmationExpiredException(UUID transferId) {
        super("the confirmation window of transfer " + transferId + " has closed");
    }
}
