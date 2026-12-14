package dev.treyer.sagapay.orchestrator.domain;

import java.util.UUID;

public class ConfirmationCodeInvalidException extends RuntimeException {

    public ConfirmationCodeInvalidException(UUID transferId) {
        super("wrong verification code for transfer " + transferId);
    }
}
