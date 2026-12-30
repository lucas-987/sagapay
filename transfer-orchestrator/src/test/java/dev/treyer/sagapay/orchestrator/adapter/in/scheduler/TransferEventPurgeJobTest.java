package dev.treyer.sagapay.orchestrator.adapter.in.scheduler;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.treyer.sagapay.orchestrator.application.port.in.PurgeExpiredTransferEventsUseCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;

class TransferEventPurgeJobTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(TransferEventPurgeJob.class);
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();

    @BeforeEach
    void captureTheLog() {
        lines.start();
        logger.addAppender(lines);
    }

    @AfterEach
    void releaseTheLog() {
        logger.detachAppender(lines);
    }

    @Test
    void theNumberOfDeletedRowsIsLogged() {
        new TransferEventPurgeJob(() -> 2).purgeExpiredTransferEvents();

        assertThat(lines.list).singleElement().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.INFO);
            assertThat(line.getMessage()).isEqualTo("expired outbox rows deleted");
            assertThat(line.getArgumentArray()).extracting(Object::toString).containsExactly("outbox.deleted.count=2");
        });
    }

    @Test
    void aRunThatDeletesNothingLogsNothing() {
        new TransferEventPurgeJob(() -> 0).purgeExpiredTransferEvents();

        assertThat(lines.list).isEmpty();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}

    @Test
    void theFirstRunWaitsOneInterval() {
        new ApplicationContextRunner()
                .withUserConfiguration(Scheduling.class)
                .withBean(PurgeExpiredTransferEventsUseCase.class, () -> mock(PurgeExpiredTransferEventsUseCase.class))
                .withBean(TransferEventPurgeJob.class)
                .withPropertyValues("outbox.purge.interval-ms=5000")
                .run(context -> assertThat(
                                context.getBean(ScheduledTaskHolder.class).getScheduledTasks())
                        .extracting(task -> (FixedDelayTask) task.getTask())
                        .extracting(FixedDelayTask::getInitialDelayDuration, FixedDelayTask::getIntervalDuration)
                        .containsExactly(tuple(Duration.ofSeconds(5), Duration.ofSeconds(5))));
    }
}
