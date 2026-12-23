package dev.treyer.sagapay.fraud.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.fraud.application.port.out.FraudCaseStorePort;
import dev.treyer.sagapay.fraud.application.port.out.FraudResultPublishingPort;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferCleared;
import dev.treyer.sagapay.fraud.application.port.out.OutgoingFraudResultEvent.TransferFlagged;
import dev.treyer.sagapay.fraud.application.port.out.SenderHistoryStorePort;
import dev.treyer.sagapay.fraud.application.port.out.TransferEventIdempotencyPort;
import dev.treyer.sagapay.fraud.domain.FraudCase;
import dev.treyer.sagapay.fraud.domain.FraudRule;
import dev.treyer.sagapay.fraud.domain.FraudRuleSettings;
import dev.treyer.sagapay.fraud.domain.FraudScorer;
import dev.treyer.sagapay.fraud.domain.SenderActivity;
import dev.treyer.sagapay.fraud.domain.TransferWithReservedFunds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class FraudEvaluationServiceTest {

    private static final UUID SENDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID KNOWN_RECIPIENT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID NEW_RECIPIENT = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID TRANSFER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID EVENT_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final Instant NOW = Instant.parse("2026-03-01T10:15:30Z");

    private final List<String> calls = new ArrayList<>();
    private final List<FraudCase> initiatedCases = new ArrayList<>();
    private final List<OutgoingFraudResultEvent> enqueuedResults = new ArrayList<>();
    private SenderActivity history = new SenderActivity(1, Set.of(KNOWN_RECIPIENT));
    private boolean alreadyRecorded;
    private RuntimeException enqueueFailure;
    private RuntimeException recordFailure;

    private final SenderHistoryStorePort historyPort = new SenderHistoryStorePort() {
        @Override
        public SenderActivity getSenderActivity(UUID senderId) {
            calls.add("history.getSenderActivity " + senderId);
            return history;
        }

        @Override
        public void recordTransfer(UUID senderId, UUID transferId) {
            calls.add("history.recordTransfer " + senderId + " " + transferId);
            if (recordFailure != null) {
                throw recordFailure;
            }
        }

        @Override
        public void recordRecipient(UUID senderId, UUID recipientId) {
            calls.add("history.recordRecipient " + senderId + " " + recipientId);
            if (recordFailure != null) {
                throw recordFailure;
            }
        }
    };
    private final TransferEventIdempotencyPort idempotencyPort = (eventId, consumer) -> {
        calls.add("idempotency.tryMarkProcessed " + eventId + " " + consumer);
        return !alreadyRecorded;
    };
    private final FraudCaseStorePort casePort = fraudCase -> {
        calls.add("case.initiate");
        initiatedCases.add(fraudCase);
    };
    private final FraudResultPublishingPort publishingPort = result -> {
        calls.add("result.enqueue " + result.getClass().getSimpleName());
        if (enqueueFailure != null) {
            throw enqueueFailure;
        }
        enqueuedResults.add(result);
    };

    private final FraudEvaluationService service = new FraudEvaluationService(
            historyPort,
            new FraudScorer(new FraudRuleSettings(
                    new BigDecimal("0.40"),
                    5,
                    new BigDecimal("0.35"),
                    new BigDecimal("0.35"),
                    new BigDecimal("500"),
                    new BigDecimal("100"),
                    new BigDecimal("0.70"),
                    "rules-v1")),
            new FraudDecisionWriter(idempotencyPort, casePort, publishingPort, Clock.fixed(NOW, ZoneOffset.UTC)));

    private static TransferWithReservedFunds reserved(UUID recipient, String amount) {
        return new TransferWithReservedFunds(EVENT_ID, TRANSFER, SENDER, recipient, Money.newInstance(amount, "EUR"));
    }

    @Test
    void aClearedTransferReadsTheHistoryStoresTheResultThenUpdatesTheHistory() {
        service.evaluateTransfer(reserved(KNOWN_RECIPIENT, "20.00"));

        assertThat(calls)
                .containsExactly(
                        "history.getSenderActivity " + SENDER,
                        "idempotency.tryMarkProcessed " + EVENT_ID + " fraud-screening",
                        "result.enqueue TransferCleared",
                        "history.recordTransfer " + SENDER + " " + TRANSFER);
    }

    @Test
    void aFlaggedTransferInitiatesItsCaseBeforeTheResultAndUpdatesTheHistoryLast() {
        service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00"));

        assertThat(calls)
                .containsExactly(
                        "history.getSenderActivity " + SENDER,
                        "idempotency.tryMarkProcessed " + EVENT_ID + " fraud-screening",
                        "case.initiate",
                        "result.enqueue TransferFlagged",
                        "history.recordTransfer " + SENDER + " " + TRANSFER);
    }

    @Test
    void anEventAlreadyRecordedWritesNothingAndLeavesTheHistoryUnchanged() {
        alreadyRecorded = true;

        service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00"));

        assertThat(calls)
                .containsExactly(
                        "history.getSenderActivity " + SENDER,
                        "idempotency.tryMarkProcessed " + EVENT_ID + " fraud-screening");
    }

    @Test
    void aDecisionThatFailsToBeStoredLeavesTheHistoryUnchanged() {
        enqueueFailure = new IllegalStateException("outbox unavailable");

        assertThatThrownBy(() -> service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00")))
                .isSameAs(enqueueFailure);

        assertThat(calls)
                .containsExactly(
                        "history.getSenderActivity " + SENDER,
                        "idempotency.tryMarkProcessed " + EVENT_ID + " fraud-screening",
                        "case.initiate",
                        "result.enqueue TransferFlagged");
    }

    @Test
    void aClearedTransferPublishesItsResultAndInitiatesNoCase() {
        service.evaluateTransfer(reserved(KNOWN_RECIPIENT, "20.00"));

        assertThat(initiatedCases).isEmpty();
        assertThat(enqueuedResults)
                .containsExactly(
                        new TransferCleared(TRANSFER, SENDER, new BigDecimal("0"), List.of(), "rules-v1", NOW));
    }

    @Test
    void aFlaggedTransferInitiatesACaseWithItsScoreReasonsAndTheHistoryItRead() {
        history = new SenderActivity(3, Set.of(KNOWN_RECIPIENT));

        service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00"));

        assertThat(initiatedCases)
                .containsExactly(new FraudCase(
                        TRANSFER,
                        SENDER,
                        Money.newInstance("500.00", "EUR"),
                        new BigDecimal("0.70"),
                        List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                        new SenderActivity(3, Set.of(KNOWN_RECIPIENT))));
    }

    @Test
    void aFlaggedTransferPublishesAFlaggedResult() {
        service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00"));

        assertThat(enqueuedResults)
                .containsExactly(new TransferFlagged(
                        TRANSFER,
                        SENDER,
                        new BigDecimal("0.70"),
                        List.of(FraudRule.NEW_RECIPIENT, FraudRule.AMOUNT_ROUND),
                        "rules-v1",
                        NOW));
    }

    @Test
    void theRulesSeeTheHistoryThatWasReadBeforeTheTransfer() {
        history = new SenderActivity(6, Set.of(KNOWN_RECIPIENT));

        service.evaluateTransfer(reserved(KNOWN_RECIPIENT, "20.00"));

        assertThat(enqueuedResults)
                .containsExactly(new TransferCleared(
                        TRANSFER, SENDER, new BigDecimal("0.40"), List.of(FraudRule.VELOCITY), "rules-v1", NOW));
    }

    // Attached to the service's logger: without a Spring context the JSON format is not
    // configured, and which test starts one first is not something a unit test may rely on.
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(FraudEvaluationService.class);

    @BeforeEach
    void captureTheServiceLogs() {
        logs.start();
        serviceLogger.addAppender(logs);
    }

    @AfterEach
    void releaseTheServiceLogs() {
        serviceLogger.detachAppender(logs);
    }

    private static List<String> fieldsOf(ILoggingEvent event) {
        return Arrays.stream(event.getArgumentArray()).map(Object::toString).toList();
    }

    @Test
    void aStoredDecisionIsLoggedWithItsOutcome() {
        service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00"));

        assertThat(logs.list)
                .extracting(ILoggingEvent::getLevel, ILoggingEvent::getMessage, FraudEvaluationServiceTest::fieldsOf)
                .containsExactly(tuple(
                        Level.INFO,
                        "fraud decision stored",
                        List.of("transfer.id=" + TRANSFER, "fraud.decision=FLAGGED", "fraud.score=0.70")));
    }

    @Test
    void aHistoryUpdateThatFailsAfterTheCommitIsLoggedAndNotRaised() {
        recordFailure = new IllegalStateException("redis down");

        service.evaluateTransfer(reserved(NEW_RECIPIENT, "500.00"));

        assertThat(enqueuedResults).hasSize(1);
        assertThat(logs.list)
                .extracting(ILoggingEvent::getLevel, ILoggingEvent::getMessage, FraudEvaluationServiceTest::fieldsOf)
                .containsExactly(
                        tuple(
                                Level.INFO,
                                "fraud decision stored",
                                List.of("transfer.id=" + TRANSFER, "fraud.decision=FLAGGED", "fraud.score=0.70")),
                        tuple(
                                Level.WARN,
                                "sender history update failed after the decision was committed",
                                List.of("transfer.id=" + TRANSFER, "sender.id=" + SENDER)));
        assertThat(logs.list.getLast().getThrowableProxy().getMessage()).isEqualTo("redis down");
    }

    @Test
    void aPostedTransferMakesItsRecipientKnown() {
        service.recordPostedTransfer(SENDER, NEW_RECIPIENT);

        assertThat(calls).containsExactly("history.recordRecipient " + SENDER + " " + NEW_RECIPIENT);
    }

    @Test
    void aRecipientUpdateThatFailsIsRaisedSoThatTheMessageIsRetried() {
        recordFailure = new IllegalStateException("redis down");

        assertThatThrownBy(() -> service.recordPostedTransfer(SENDER, NEW_RECIPIENT))
                .isSameAs(recordFailure);
    }
}
