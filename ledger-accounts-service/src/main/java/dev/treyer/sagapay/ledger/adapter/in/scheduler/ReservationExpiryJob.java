package dev.treyer.sagapay.ledger.adapter.in.scheduler;

import dev.treyer.sagapay.ledger.application.LogFields;
import dev.treyer.sagapay.ledger.application.port.in.ExpireOverdueReservationsUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static net.logstash.logback.argument.StructuredArguments.kv;

/** Active in every profile: an abandoned reservation is a production concern. */
@Component
public class ReservationExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryJob.class);

    private final ExpireOverdueReservationsUseCase expireOverdueReservationsUseCase;

    public ReservationExpiryJob(ExpireOverdueReservationsUseCase expireOverdueReservationsUseCase) {
        this.expireOverdueReservationsUseCase = expireOverdueReservationsUseCase;
    }

    /** {@code fixedDelay}, so a slow run cannot overlap with the next one. */
    @Scheduled(fixedDelayString = "${ledger.reservation.expiry-interval-ms:60000}")
    public void expireOverdueReservations() {
        int expired = expireOverdueReservationsUseCase.expireOverdueReservations();
        if (expired > 0) {
            log.info("overdue reservations expired", kv(LogFields.EXPIRED_RESERVATION_COUNT, expired));
        }
    }
}
