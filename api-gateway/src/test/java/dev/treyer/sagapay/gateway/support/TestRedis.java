package dev.treyer.sagapay.gateway.support;

import org.testcontainers.containers.GenericContainer;

/** A Redis of the image the Compose file uses, started once per JVM and removed when it ends. */
public final class TestRedis {

    private static final int REDIS_PORT = 6379;

    private static final GenericContainer<?> CONTAINER = start();

    private TestRedis() {}

    public static String host() {
        return CONTAINER.getHost();
    }

    public static int port() {
        return CONTAINER.getMappedPort(REDIS_PORT);
    }

    private static GenericContainer<?> start() {
        GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(REDIS_PORT);
        redis.start();
        return redis;
    }
}
