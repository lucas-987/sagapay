package dev.treyer.sagapay.orchestrator.application.service;

import java.time.Duration;

/** How long the transfer events are kept, and how many one run deletes. */
public record TransferEventPurgeSettings(Duration retention, int batchSize) {}
