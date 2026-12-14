package dev.treyer.sagapay.orchestrator.adapter.in.kafka;

import dev.treyer.sagapay.orchestrator.domain.ScreeningDecision;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** The part of a fraud result CloudEvent that the orchestrator reads; every other field is ignored. */
record FraudResultMessage(UUID id, Payload data) {

    record Payload(UUID transferId, ScreeningDecision decision, BigDecimal score, List<String> reasons) {}
}
