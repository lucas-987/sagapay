package dev.treyer.sagapay.fraud.application.service;

import java.time.Duration;

/** How long the fraud results are kept, and how many one run deletes. */
public record FraudResultPurgeSettings(Duration retention, int batchSize) {}
