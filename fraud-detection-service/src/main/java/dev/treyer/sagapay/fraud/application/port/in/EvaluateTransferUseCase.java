package dev.treyer.sagapay.fraud.application.port.in;

import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;

public interface EvaluateTransferUseCase {

    void evaluateTransfer(TransferWithReservedFunds transfer);
}
