package dev.treyer.sagapay.orchestrator.e2e;

import dev.treyer.sagapay.orchestrator.PublishingTestcontainersConfiguration;
import dev.treyer.sagapay.orchestrator.TransfersTopic;
import dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc.FixedLedgerTokenProvider;
import dev.treyer.sagapay.orchestrator.security.TestJwtConfiguration;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

/**
 * What a transfer publishes on {@code payments.transfers}, from its request to its end, against a
 * real ledger and the connector of the outbox. The fraud results are published by the test.
 */
@Testcontainers
@Import({
    PublishingTestcontainersConfiguration.class,
    TestJwtConfiguration.class,
    FixedLedgerTokenProvider.Configuration.class
})
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "ledger.grpc.deadline-ms=5000",
            "saga.screening.timeout-ms=8000",
            "saga.confirmation.window-ms=30000",
            "saga.expiry.interval-ms=500"
        })
class TransferPublicationE2ETest {

    private static final Network NETWORK = Network.newNetwork();
    private static final Duration WAIT = Duration.ofSeconds(30);

    @Container
    private static final PostgreSQLContainer LEDGER_POSTGRES = E2ESupport.ledgerPostgres(NETWORK);

    @Container
    private static final GenericContainer<?> LEDGER = E2ESupport.ledger(NETWORK, LEDGER_POSTGRES);

    @DynamicPropertySource
    static void ledgerTargets(DynamicPropertyRegistry registry) {
        E2ESupport.pointOrchestratorAt(registry, LEDGER);
    }

    @LocalServerPort
    private int orchestratorPort;

    @Autowired
    private KafkaTemplate<String, byte[]> kafka;

    @Autowired
    private KafkaContainer kafkaContainer;

    private RestClient orchestrator() {
        return RestClient.create("http://localhost:" + orchestratorPort);
    }

    private UUID account(String handle) {
        return E2ESupport.lookupAccountId(
                RestClient.create("http://" + LEDGER.getHost() + ":" + LEDGER.getMappedPort(8081)), handle);
    }

    private UUID transfer(UUID senderId, UUID recipientId) {
        return UUID.fromString(
                (String) E2ESupport.send(orchestrator(), senderId, recipientId, "20.00", UUID.randomUUID())
                        .getBody()
                        .get("id"));
    }

    private void waitForStatus(UUID transferId, UUID senderId, String status) {
        E2ESupport.waitForStatus(orchestrator(), transferId, senderId, status, WAIT);
    }

    private void assertPublished(UUID senderId, UUID transferId, String... types) {
        List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
        await().atMost(WAIT).untilAsserted(() -> {
            records.clear();
            records.addAll(TransfersTopic.recordsKeyedBy(kafkaContainer.getBootstrapServers(), senderId.toString()));
            assertThat(records).hasSize(types.length);
        });
        assertThat(records)
                .extracting(
                        record -> TransfersTopic.headerOf(record, "ce_type"),
                        record -> TransfersTopic.headerOf(record, "ce_subject"))
                .containsExactly(Arrays.stream(types)
                        .map(type -> tuple(type, transferId.toString()))
                        .toArray(Tuple[]::new));
    }

    @Test
    void aSettledTransferPublishesItsEventsInOrder() {
        UUID senderId = account("marco");

        UUID transferId = transfer(senderId, account("ines"));
        E2ESupport.publishFraudResultOnceScreening(orchestrator(), kafka, transferId, senderId, "CLEARED");
        waitForStatus(transferId, senderId, "POSTED");

        assertPublished(senderId, transferId, "TransferInitiated.v1", "FundsReserved.v1", "TransferPosted.v1");
    }

    @Test
    void aTransferWhoseScreeningIsNeverAnsweredPublishesItsFailureAfterItsOtherEvents() {
        UUID senderId = account("julien");

        UUID transferId = transfer(senderId, account("tomasz"));
        waitForStatus(transferId, senderId, "FAILED");

        assertPublished(senderId, transferId, "TransferInitiated.v1", "FundsReserved.v1", "TransferFailed.v1");
    }

    @Test
    void aBlockedTransferThatIsConfirmedPublishesItsEventsInOrder() {
        UUID senderId = account("gina");

        UUID transferId = transfer(senderId, account("hugo"));
        E2ESupport.publishFraudResultOnceScreening(orchestrator(), kafka, transferId, senderId, "FLAGGED");
        waitForStatus(transferId, senderId, "BLOCKED");
        orchestrator()
                .post()
                .uri("/v1/transfers/{id}:confirm", transferId)
                .header("Authorization", E2ESupport.bearer(senderId))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"verificationToken\": \"test-verification-code\"}")
                .retrieve()
                .toBodilessEntity();
        waitForStatus(transferId, senderId, "POSTED");

        assertPublished(
                senderId,
                transferId,
                "TransferInitiated.v1",
                "FundsReserved.v1",
                "TransferBlocked.v1",
                "TransferPosted.v1");
    }
}
