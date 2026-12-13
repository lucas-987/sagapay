package dev.treyer.sagapay.ledger.adapter.in.scheduler;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.treyer.sagapay.ledger.application.port.in.ExpireOverdueReservationsUseCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static net.logstash.logback.argument.StructuredArguments.kv;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReservationExpiryJobTest {

    private final ExpireOverdueReservationsUseCase useCase = mock(ExpireOverdueReservationsUseCase.class);
    private final ReservationExpiryJob job = new ReservationExpiryJob(useCase);

    private final Logger logger = (Logger) LoggerFactory.getLogger(ReservationExpiryJob.class);
    private final ListAppender<ILoggingEvent> log = new ListAppender<>();

    @BeforeEach
    void captureTheLog() {
        log.start();
        logger.addAppender(log);
    }

    @AfterEach
    void releaseTheLog() {
        logger.detachAppender(log);
    }

    @Test
    void saysHowManyReservationsItExpired() {
        when(useCase.expireOverdueReservations()).thenReturn(2);

        job.expireOverdueReservations();

        assertThat(log.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getMessage()).isEqualTo("overdue reservations expired");
            assertThat(event.getArgumentArray()).containsExactly(kv("reservation.expired.count", 2));
        });
    }

    @Test
    void saysNothingWhenNoneWasOverdue() {
        job.expireOverdueReservations();

        verify(useCase).expireOverdueReservations();
        assertThat(log.list).isEmpty();
    }
}
