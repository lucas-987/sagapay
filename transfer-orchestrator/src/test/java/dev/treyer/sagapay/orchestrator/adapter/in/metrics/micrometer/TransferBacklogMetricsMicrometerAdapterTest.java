package dev.treyer.sagapay.orchestrator.adapter.in.metrics.micrometer;

import dev.treyer.sagapay.orchestrator.application.port.in.ComputeUnsettledTransferCountByStatusQuery;
import dev.treyer.sagapay.orchestrator.domain.TransferStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TransferBacklogMetricsMicrometerAdapterTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final ComputeUnsettledTransferCountByStatusQuery query =
            mock(ComputeUnsettledTransferCountByStatusQuery.class);

    private double unsettled(String status) {
        return registry.get("transfer.unsettled").tag("status", status).gauge().value();
    }

    @Test
    void eachStateWaitingToSettleHasItsOwnGaugeReadFromTheQueryAtEachRead() {
        when(query.computeUnsettledTransferCountByStatus())
                .thenReturn(Map.of(
                        TransferStatus.INITIATED, 1L,
                        TransferStatus.SCREENING, 2L,
                        TransferStatus.CLEARED, 3L,
                        TransferStatus.BLOCKED, 4L));
        new TransferBacklogMetricsMicrometerAdapter(query).bindTo(registry);

        assertThat(unsettled("initiated")).isEqualTo(1);
        assertThat(unsettled("screening")).isEqualTo(2);
        assertThat(unsettled("cleared")).isEqualTo(3);
        assertThat(unsettled("blocked")).isEqualTo(4);
    }

    @Test
    void aStateWithNoTransferReadsZero() {
        when(query.computeUnsettledTransferCountByStatus()).thenReturn(Map.of(TransferStatus.CLEARED, 5L));
        new TransferBacklogMetricsMicrometerAdapter(query).bindTo(registry);

        assertThat(unsettled("initiated")).isZero();
        assertThat(unsettled("cleared")).isEqualTo(5);
    }

    @Test
    void theGaugeFollowsTheQueryBetweenTwoReads() {
        when(query.computeUnsettledTransferCountByStatus()).thenReturn(Map.of(TransferStatus.CLEARED, 5L));
        new TransferBacklogMetricsMicrometerAdapter(query).bindTo(registry);
        assertThat(unsettled("cleared")).isEqualTo(5);

        when(query.computeUnsettledTransferCountByStatus()).thenReturn(Map.of(TransferStatus.CLEARED, 2L));

        assertThat(unsettled("cleared")).isEqualTo(2);
    }

    @Test
    void onlyTheStatesNotSettledYetAreMeasured() {
        new TransferBacklogMetricsMicrometerAdapter(query).bindTo(registry);

        assertThat(registry.find("transfer.unsettled").gauges())
                .extracting(Gauge::getId)
                .extracting(id -> id.getTag("status"))
                .containsExactlyInAnyOrder("initiated", "screening", "cleared", "blocked");
    }
}
