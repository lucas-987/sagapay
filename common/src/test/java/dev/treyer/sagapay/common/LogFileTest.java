package dev.treyer.sagapay.common;

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shared log format also writes each service's structured lines to a rolling file: the
 * Collector reads it when the observability profile runs, and without the profile it must stay
 * bounded.
 */
class LogFileTest {

    private static final String CONFIGURATION = """
            <configuration><include resource="logback/sagapay-base.xml"/></configuration>
            """;

    @TempDir
    Path directory;

    private PrintStream standardOutput;

    // The shared configuration also writes to standard output: keep the build log clean.
    @BeforeEach
    void silenceStandardOutput() {
        standardOutput = System.out;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
    }

    @AfterEach
    void restoreStandardOutput() {
        System.setOut(standardOutput);
    }

    private LoggerContext contextWith(String... properties) throws IOException, JoranException {
        Path configuration = Files.writeString(directory.resolve("logback-test-config.xml"), CONFIGURATION);
        LoggerContext context = new LoggerContext();
        context.setMDCAdapter(new ch.qos.logback.classic.util.LogbackMDCAdapter());
        context.putProperty("SERVICE_NAME", "ledger-accounts-service");
        context.putProperty("SERVICE_VERSION", "1.2.3");
        context.putProperty("LOG_FILE_DIR", directory.resolve("logs").toString());
        for (int i = 0; i < properties.length; i += 2) {
            context.putProperty(properties[i], properties[i + 1]);
        }
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(configuration.toUri().toURL());
        return context;
    }

    private List<String> filesOfLogDirectory() throws IOException {
        try (Stream<Path> files = Files.list(directory.resolve("logs"))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private List<String> messagesOf(String file) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        List<String> messages = new java.util.ArrayList<>();
        for (String line : Files.readAllLines(directory.resolve("logs").resolve(file))) {
            messages.add(mapper.readTree(line).get("message").asText());
        }
        return messages;
    }

    // Stopping the context clears its properties before the file writer has emptied its queue, and
    // a line encoded at that moment is lost: the writer is stopped first.
    private static void stopTheFileWriterThenTheContext(LoggerContext context) {
        context.getLogger(Logger.ROOT_LOGGER_NAME)
                .getAppender("ASYNC_FILE_JSON")
                .stop();
        context.stop();
    }

    // Lets the file writer empty its queue, so that a long loop never fills it.
    private static void waitUntilTheFileWriterIsIdle(LoggerContext context) throws InterruptedException {
        AsyncAppender queue =
                (AsyncAppender) context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("ASYNC_FILE_JSON");
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while (queue.getNumberOfElementsInQueue() > 0 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(queue.getNumberOfElementsInQueue()).isZero();
    }

    @Test
    void aLineIsWrittenAsOneJsonObjectWithItsCorrelationAndItsFields() throws Exception {
        LoggerContext context = contextWith();
        context.getMDCAdapter().put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        context.getMDCAdapter().put("spanId", "00f067aa0ba902b7");
        Logger logger = context.getLogger("test");

        logger.info("transfer posted {}", net.logstash.logback.argument.StructuredArguments.kv("transfer.id", "t-1"));
        stopTheFileWriterThenTheContext(context);

        List<String> lines = Files.readAllLines(directory.resolve("logs/ledger-accounts-service.log"));
        assertThat(lines).hasSize(1);
        JsonNode line = new ObjectMapper().readTree(lines.getFirst());
        assertThat(line.get("message").asText()).isEqualTo("transfer posted transfer.id=t-1");
        assertThat(line.get("transfer.id").asText()).isEqualTo("t-1");
        assertThat(line.get("traceId").asText()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(line.get("spanId").asText()).isEqualTo("00f067aa0ba902b7");
        assertThat(line.get("service").asText()).isEqualTo("ledger-accounts-service");
        assertThat(line.get("version").asText()).isEqualTo("1.2.3");
        assertThat(line.get("level").asText()).isEqualTo("INFO");
    }

    @Test
    void theFileRotatesAtItsSizeAndKeepsTheConfiguredNumberOfRotatedFiles() throws Exception {
        LoggerContext context = contextWith("LOG_FILE_MAX_SIZE", "2KB", "LOG_FILE_MAX_FILES", "3");
        Logger logger = context.getLogger("test");

        for (int i = 0; i < 400; i++) {
            logger.info("line {}", i);
        }
        stopTheFileWriterThenTheContext(context);

        assertThat(filesOfLogDirectory())
                .containsExactly(
                        "ledger-accounts-service.log",
                        "ledger-accounts-service.log.1",
                        "ledger-accounts-service.log.2",
                        "ledger-accounts-service.log.3");
        for (String file : filesOfLogDirectory()) {
            assertThat(Files.size(directory.resolve("logs").resolve(file)))
                    .as(file)
                    .isLessThan(2048 + 512);
        }
    }

    @Test
    void theFileKeepsTheNewestLinesWhenItRotates() throws Exception {
        LoggerContext context = contextWith("LOG_FILE_MAX_SIZE", "2KB", "LOG_FILE_MAX_FILES", "1");
        Logger logger = context.getLogger("test");

        for (int i = 0; i < 400; i++) {
            logger.info("line {}", i);
        }
        stopTheFileWriterThenTheContext(context);

        List<String> retained = new java.util.ArrayList<>(messagesOf("ledger-accounts-service.log.1"));
        retained.addAll(messagesOf("ledger-accounts-service.log"));
        int oldestRetained = Integer.parseInt(retained.getFirst().substring("line ".length()));
        assertThat(oldestRetained).isPositive();
        assertThat(retained)
                .isEqualTo(IntStream.range(oldestRetained, 400)
                        .mapToObj(i -> "line " + i)
                        .toList());
    }

    @Test
    void underTheSizeEveryLineStaysInTheActiveFile() throws Exception {
        LoggerContext context = contextWith();
        Logger logger = context.getLogger("test");

        for (int i = 0; i < 10; i++) {
            logger.info("line {}", i);
        }
        stopTheFileWriterThenTheContext(context);

        assertThat(filesOfLogDirectory()).containsExactly("ledger-accounts-service.log");
        assertThat(messagesOf("ledger-accounts-service.log"))
                .isEqualTo(IntStream.range(0, 10).mapToObj(i -> "line " + i).toList());
    }

    @Test
    void aBurstBelowTheQueueSizeLosesNoLine() throws Exception {
        LoggerContext context = contextWith();
        Logger logger = context.getLogger("test");

        for (int i = 0; i < 5000; i++) {
            logger.info("line {}", i);
        }
        stopTheFileWriterThenTheContext(context);

        assertThat(filesOfLogDirectory()).containsExactly("ledger-accounts-service.log");
        assertThat(messagesOf("ledger-accounts-service.log"))
                .isEqualTo(IntStream.range(0, 5000).mapToObj(i -> "line " + i).toList());
    }

    @Test
    void severalThreadsLoggingAtOnceLoseNoLineBelowTheQueueSize() throws Exception {
        LoggerContext context = contextWith();
        Logger logger = context.getLogger("test");
        List<Thread> writers = IntStream.range(0, 4)
                .mapToObj(writer -> new Thread(() -> {
                    for (int i = 0; i < 1000; i++) {
                        logger.info("writer {} line {}", writer, i);
                    }
                }))
                .toList();

        writers.forEach(Thread::start);
        for (Thread writer : writers) {
            writer.join();
        }
        stopTheFileWriterThenTheContext(context);

        List<String> expected = IntStream.range(0, 4)
                .boxed()
                .flatMap(writer -> IntStream.range(0, 1000).mapToObj(i -> "writer " + writer + " line " + i))
                .sorted()
                .toList();
        assertThat(messagesOf("ledger-accounts-service.log").stream().sorted().toList())
                .isEqualTo(expected);
    }

    @Test
    void theFileQueueNeverBlocksTheCaller() throws Exception {
        LoggerContext context = contextWith();

        AsyncAppender queue =
                (AsyncAppender) context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("ASYNC_FILE_JSON");

        assertThat(queue.isNeverBlock()).isTrue();
        context.stop();
    }

    @Test
    void withoutConfigurationTheFilesAreBoundedToTenMegabytesAndFourRotatedFiles() throws Exception {
        LoggerContext context = contextWith();
        Logger logger = context.getLogger("test");
        String kilobyte = "x".repeat(1000);

        for (int i = 0; i < 70_000; i++) {
            logger.info("{}", kilobyte);
            if (i % 1000 == 999) {
                waitUntilTheFileWriterIsIdle(context);
            }
        }
        stopTheFileWriterThenTheContext(context);

        assertThat(filesOfLogDirectory())
                .containsExactly(
                        "ledger-accounts-service.log",
                        "ledger-accounts-service.log.1",
                        "ledger-accounts-service.log.2",
                        "ledger-accounts-service.log.3",
                        "ledger-accounts-service.log.4");
        for (String file : filesOfLogDirectory()) {
            assertThat(Files.size(directory.resolve("logs").resolve(file)))
                    .as(file)
                    .isLessThan(10 * 1024 * 1024 + 2048);
        }
    }
}
