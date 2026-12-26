package dev.treyer.sagapay.orchestrator.adapter.out.ledger.grpc;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;

import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * The channel to the ledger, replaced when the orchestrator's certificate is renewed. The ledger
 * only accepts a token on a connection made with the certificate the token is bound to, so a renewal
 * waits for the calls under way, and a call takes its token and reaches the ledger with no renewal in
 * between.
 */
public final class LedgerGrpcConnection extends Channel {

    // Fair, so that a renewal is not put off for ever by calls that overlap one another.
    private final ReadWriteLock certificateRenewalLock = new ReentrantReadWriteLock(true);
    private volatile ManagedChannel channel;

    public LedgerGrpcConnection(ManagedChannel channel) {
        this.channel = channel;
    }

    /** Runs {@code ledgerCall}, the certificate of the connection staying the same throughout. */
    <T> T runWithSameCertificate(Supplier<T> ledgerCall) {
        certificateRenewalLock.readLock().lock();
        try {
            return ledgerCall.get();
        } finally {
            certificateRenewalLock.readLock().unlock();
        }
    }

    /**
     * Moves to a channel made with the renewed certificate. {@code renewToken} runs while no call is
     * under way, like the change of channel.
     */
    public void renewCertificate(ManagedChannel renewedChannel, Runnable renewToken) {
        certificateRenewalLock.writeLock().lock();
        try {
            renewToken.run();
            ManagedChannel previous = channel;
            channel = renewedChannel;
            previous.shutdown();
        } finally {
            certificateRenewalLock.writeLock().unlock();
        }
    }

    @Override
    public <Q, R> ClientCall<Q, R> newCall(MethodDescriptor<Q, R> method, CallOptions options) {
        return channel.newCall(method, options);
    }

    @Override
    public String authority() {
        return channel.authority();
    }
}
