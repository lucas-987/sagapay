package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static dev.treyer.sagapay.ledger.v1.LedgerServiceGrpc.getReserveFundsMethod;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LedgerGrpcConnectionTest {

    private final ManagedChannel first = mock(ManagedChannel.class);
    private final ManagedChannel renewed = mock(ManagedChannel.class);
    private final LedgerGrpcConnection connection = new LedgerGrpcConnection(first);

    @Test
    void aRenewalWaitsForTheCallsUnderWay() throws Exception {
        List<String> events = new ArrayList<>();
        CountDownLatch calling = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Thread call = new Thread(() -> connection.runWithSameCertificate(() -> {
            calling.countDown();
            awaitQuietly(finish);
            events.add("call finished");
            return null;
        }));
        call.start();
        calling.await();
        Thread renewal = new Thread(() -> connection.renewCertificate(renewed, () -> events.add("token renewed")));
        renewal.start();
        Awaitility.await().until(() -> renewal.getState() == Thread.State.WAITING);
        verifyNoInteractions(first);

        finish.countDown();
        call.join();
        renewal.join();

        assertThat(events).containsExactly("call finished", "token renewed");
        verify(first).shutdown();
    }

    @Test
    void aCallStartedDuringARenewalWaitsAndGoesThroughTheNewChannel() throws Exception {
        List<String> events = new ArrayList<>();
        CountDownLatch renewing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(renewed.authority()).thenReturn("ledger-accounts-service:9091");
        Thread renewal = new Thread(() -> connection.renewCertificate(renewed, () -> {
            renewing.countDown();
            awaitQuietly(finish);
            events.add("token renewed");
        }));
        renewal.start();
        renewing.await();
        Thread call = new Thread(
                () -> connection.runWithSameCertificate(() -> events.add("call through " + connection.authority())));
        call.start();
        Awaitility.await().until(() -> call.getState() == Thread.State.WAITING);

        finish.countDown();
        call.join();
        renewal.join();

        assertThat(events).containsExactly("token renewed", "call through ledger-accounts-service:9091");
    }

    @Test
    void callsAfterARenewalGoThroughTheNewChannel() {
        MethodDescriptor<?, ?> method = getReserveFundsMethod();
        when(renewed.authority()).thenReturn("ledger-accounts-service:9091");

        connection.renewCertificate(renewed, () -> {});
        connection.newCall(method, CallOptions.DEFAULT);

        assertThat(connection.authority()).isEqualTo("ledger-accounts-service:9091");
        verify(renewed).newCall(method, CallOptions.DEFAULT);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
