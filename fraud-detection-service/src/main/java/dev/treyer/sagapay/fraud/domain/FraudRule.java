package dev.treyer.sagapay.fraud.domain;

import java.math.BigDecimal;

public enum FraudRule {
    VELOCITY {
        @Override
        boolean isTriggeredBy(TransferToEvaluate transfer, SenderActivity activity, FraudRuleSettings settings) {
            return activity.transfersInWindow() > settings.velocityMaxInWindow();
        }
    },
    NEW_RECIPIENT {
        @Override
        boolean isTriggeredBy(TransferToEvaluate transfer, SenderActivity activity, FraudRuleSettings settings) {
            return !activity.recentRecipients().contains(transfer.recipientId());
        }
    },
    AMOUNT_ROUND {
        @Override
        boolean isTriggeredBy(TransferToEvaluate transfer, SenderActivity activity, FraudRuleSettings settings) {
            BigDecimal amount = transfer.amount().amount();
            return amount.compareTo(settings.amountRoundThreshold()) >= 0
                    && amount.remainder(settings.amountRoundStep()).signum() == 0;
        }
    };

    abstract boolean isTriggeredBy(TransferToEvaluate transfer, SenderActivity activity, FraudRuleSettings settings);
}
