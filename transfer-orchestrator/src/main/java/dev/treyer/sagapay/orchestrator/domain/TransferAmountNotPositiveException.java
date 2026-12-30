package dev.treyer.sagapay.orchestrator.domain;

import java.math.BigDecimal;

/**
 * A transfer moves money from the sender to the recipient, so there is nothing to send at zero or
 * below.
 */
public class TransferAmountNotPositiveException extends RuntimeException {

    public TransferAmountNotPositiveException(BigDecimal amount) {
        super("the amount of a transfer must be above zero: " + amount.toPlainString());
    }
}
