package dev.treyer.sagapay.gateway.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A TCP relay in front of a server, which a test can stop (connections are cut and refused) or
 * stall (connections stay open and nothing passes until it resumes), on a port that never changes.
 */
public final class FaultProxy {

    private final String targetHost;
    private final int targetPort;
    private final int port;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final Object gate = new Object();
    private final AtomicInteger openedConnections = new AtomicInteger();
    private ServerSocket server;
    private boolean stalled;

    private FaultProxy(String targetHost, int targetPort) {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.server = listen(0);
        this.port = server.getLocalPort();
        accept(server);
    }

    public static FaultProxy before(String targetHost, int targetPort) {
        return new FaultProxy(targetHost, targetPort);
    }

    public int port() {
        return port;
    }

    public int countOpenedConnections() {
        return openedConnections.get();
    }

    public void stop() throws IOException {
        server.close();
        for (Socket socket : sockets) {
            socket.close();
        }
        sockets.clear();
    }

    public void stall() {
        synchronized (gate) {
            stalled = true;
        }
    }

    /** Lets everything through again, whether the proxy was stopped or stalled. */
    public void resume() {
        synchronized (gate) {
            stalled = false;
            gate.notifyAll();
        }
        if (server.isClosed()) {
            server = listen(port);
            accept(server);
        }
    }

    private static ServerSocket listen(int port) {
        try {
            ServerSocket listening = new ServerSocket();
            listening.setReuseAddress(true);
            listening.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return listening;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void accept(ServerSocket listening) {
        Thread.ofVirtual().start(() -> {
            while (!listening.isClosed()) {
                try {
                    Socket client = listening.accept();
                    openedConnections.incrementAndGet();
                    Socket target = new Socket(targetHost, targetPort);
                    sockets.add(client);
                    sockets.add(target);
                    relay(client, target);
                    relay(target, client);
                } catch (IOException e) {
                    // The proxy was stopped, or the client gave up before the relay was in place.
                }
            }
        });
    }

    private void relay(Socket from, Socket to) {
        Thread.ofVirtual().start(() -> {
            try (from;
                    to;
                    InputStream input = from.getInputStream();
                    OutputStream output = to.getOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int read = input.read(buffer); read >= 0; read = input.read(buffer)) {
                    awaitOpenGate();
                    output.write(buffer, 0, read);
                    output.flush();
                }
            } catch (IOException e) {
                // Either side closed the connection.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void awaitOpenGate() throws InterruptedException {
        synchronized (gate) {
            while (stalled) {
                gate.wait();
            }
        }
    }
}
