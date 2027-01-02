package dev.treyer.sagapay.gateway.support;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** A local HTTP server standing in for the identity provider's key endpoint, started once per JVM. */
public final class TestIdentityProvider {

    // Before the server: its handler counts into it.
    private static final AtomicInteger KEY_SET_READS = new AtomicInteger();

    private static final HttpServer SERVER = start();

    private TestIdentityProvider() {}

    public static String jwkSetUri() {
        return "http://localhost:" + SERVER.getAddress().getPort() + "/jwks";
    }

    /** How many times the key set has been read since the JVM started. */
    public static int countKeySetReads() {
        return KEY_SET_READS.get();
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/jwks", exchange -> {
                KEY_SET_READS.incrementAndGet();
                byte[] body = TestTokens.jwkSetJson().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
