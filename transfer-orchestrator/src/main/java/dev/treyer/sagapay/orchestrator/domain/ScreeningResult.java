package dev.treyer.sagapay.orchestrator.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** {@code eventId} identifies the message that carried the result, for deduplication. */
public record ScreeningResult(
        UUID eventId, UUID transferId, ScreeningDecision decision, BigDecimal score, List<String> reasons) {}
