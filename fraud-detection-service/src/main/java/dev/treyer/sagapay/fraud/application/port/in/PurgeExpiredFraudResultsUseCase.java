package dev.treyer.sagapay.fraud.application.port.in;

/** Deletes the fraud results kept longer than their retention period. */
public interface PurgeExpiredFraudResultsUseCase {

    /** @return how many results one batch deleted */
    int purgeExpiredFraudResults();
}
