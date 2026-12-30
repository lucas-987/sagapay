package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import dev.treyer.sagapay.orchestrator.EventPayloads;
import dev.treyer.sagapay.orchestrator.security.TestTokens;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** What the activity stream tests share: a published event in the form the outbox gives it, and a
 * client that reads the server-sent events a user is pushed. */
public final class ActivityStreamSupport {

    static final String GROUP_PREFIX = "orchestrator-activity-";
    static final Duration PATIENCE = Duration.ofSeconds(30);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ActivityStreamSupport() {}

    /** The listener reads from the latest offset: nothing is published before its partition is assigned. */
    public static void awaitStreamListenerAssigned(KafkaListenerEndpointRegistry registry) {
        MessageListenerContainer container = streamContainer(registry);
        ContainerTestUtils.waitForAssignment(container, 1);
    }

    static MessageListenerContainer streamContainer(KafkaListenerEndpointRegistry registry) {
        return registry.getListenerContainers().stream()
                .filter(c -> c.getGroupId() != null && c.getGroupId().startsWith(GROUP_PREFIX))
                .findFirst()
                .orElseThrow();
    }

    /** An event of {@code payments.transfers} as the outbox relay job publishes it, keyed by the sender. */
    public static void publish(
            KafkaTemplate<String, byte[]> kafka,
            UUID eventId,
            String type,
            UUID transferId,
            UUID senderId,
            UUID recipientId,
            String reason) {
        SpecificRecord event = switch (type) {
            case "TransferPosted.v1" -> new TransferPosted(transferId, senderId, recipientId, "80.0000", "EUR");
            case "TransferFailed.v1" ->
                new TransferFailed(
                        transferId,
                        senderId,
                        recipientId,
                        "80.0000",
                        "EUR",
                        dev.treyer.sagapay.transfer.v1.FailureReason.valueOf(reason));
            case "FundsReserved.v1" -> new FundsReserved(transferId, senderId, recipientId, "80.0000", "EUR");
            case "TransferInitiated.v1" -> new TransferInitiated(transferId, senderId, recipientId, "80.0000", "EUR");
            default -> throw new IllegalArgumentException("no event of type " + type + " is published here");
        };
        send(kafka, eventId, type, transferId, senderId, EventPayloads.encode(event));
    }

    public static void publishBlocked(
            KafkaTemplate<String, byte[]> kafka,
            UUID eventId,
            UUID transferId,
            UUID senderId,
            UUID recipientId,
            String confirmationDeadline) {
        TransferBlocked event = new TransferBlocked(
                transferId, senderId, recipientId, "80.0000", "EUR", Instant.parse(confirmationDeadline));
        send(kafka, eventId, "TransferBlocked.v1", transferId, senderId, EventPayloads.encode(event));
    }

    private static void send(
            KafkaTemplate<String, byte[]> kafka,
            UUID eventId,
            String type,
            UUID transferId,
            UUID senderId,
            byte[] value) {
        ProducerRecord<String, byte[]> record = new ProducerRecord<>("payments.transfers", senderId.toString(), value);
        record.headers().add("ce_specversion", "1.0".getBytes(StandardCharsets.UTF_8));
        record.headers().add("ce_id", eventId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("ce_source", "transfer-orchestrator".getBytes(StandardCharsets.UTF_8));
        record.headers().add("ce_type", type.getBytes(StandardCharsets.UTF_8));
        record.headers().add("ce_subject", transferId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("ce_time", "2026-11-01T10:00:00Z".getBytes(StandardCharsets.UTF_8));
        kafka.send(record).join();
    }

    /** What the stream pushes: the data of the event with the fields of the contract only. */
    public static Map<String, Object> data(UUID transferId, UUID senderId, UUID recipientId) {
        return Map.of(
                "transferId", transferId.toString(),
                "senderId", senderId.toString(),
                "recipientId", recipientId.toString(),
                "amount", "80.0000",
                "currency", "EUR");
    }

    public static Map<String, Object> dataWithCause(UUID transferId, UUID senderId, UUID recipientId, String cause) {
        Map<String, Object> data = new java.util.HashMap<>(data(transferId, senderId, recipientId));
        data.put("cause", cause);
        return data;
    }

    public static Map<String, Object> dataWithDeadline(
            UUID transferId, UUID senderId, UUID recipientId, String confirmationDeadline) {
        Map<String, Object> data = new java.util.HashMap<>(data(transferId, senderId, recipientId));
        data.put("confirmationDeadline", confirmationDeadline);
        return data;
    }

    public record Event(String id, String name, Map<?, ?> data) {}

    /** An open stream of one user, read in the background. */
    public static final class Stream implements AutoCloseable {

        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final List<String> dataLines = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final HttpResponse<java.util.stream.Stream<String>> response;
        private final Thread reader;
        private volatile boolean ended;

        public Stream(HttpClient http, int port, UUID userId) throws IOException, InterruptedException {
            this(http, "http://localhost:" + port, TestTokens.forSubject(userId));
        }

        /** {@code baseUrl} is the address of whatever serves the stream, a gateway or the service itself. */
        public Stream(HttpClient http, String baseUrl, String token) throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/activity:stream"))
                    .header("Accept", "text/event-stream")
                    .header("Authorization", "Bearer " + token)
                    .build();
            response = http.send(request, HttpResponse.BodyHandlers.ofLines());
            reader = Thread.ofPlatform().daemon().start(this::read);
        }

        int status() {
            return response.statusCode();
        }

        String contentType() {
            return response.headers().firstValue("Content-Type").orElse(null);
        }

        boolean ended() {
            return ended;
        }

        private void read() {
            String id = null;
            String name = null;
            String data = null;
            try (java.util.stream.Stream<String> lines = response.body()) {
                for (String line : (Iterable<String>) lines::iterator) {
                    if (line.isEmpty()) {
                        if (name != null) {
                            dataLines.add(data);
                            events.add(new Event(id, name, JSON.readValue(data, Map.class)));
                        }
                        id = null;
                        name = null;
                        data = null;
                    } else if (line.startsWith("id:")) {
                        id = line.substring(3).trim();
                    } else if (line.startsWith("event:")) {
                        name = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        data = line.substring(5).trim();
                    }
                }
            } catch (RuntimeException e) {
                // The connection was closed under the reader: the stream is over.
            } finally {
                ended = true;
            }
        }

        /** Waits for {@code count} events and returns them. */
        public List<Event> take(int count) throws InterruptedException {
            List<Event> taken = new ArrayList<>();
            long deadline = System.nanoTime() + PATIENCE.toNanos();
            while (taken.size() < count) {
                Event event = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (event == null) {
                    throw new AssertionError("expected " + count + " events, got " + taken);
                }
                taken.add(event);
            }
            return taken;
        }

        /** The {@code data} lines of the events read so far, as the server wrote them. */
        public List<String> dataLines() {
            return List.copyOf(dataLines);
        }

        @Override
        public void close() {
            response.body().close();
        }
    }
}
