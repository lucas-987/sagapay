package dev.treyer.sagapay.buildrules.naming;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Where a class stands in the hexagon, from its package below the base package of its module. */
record Layer(List<String> segments) {

    // The classes generated from the contracts keep the names of their contract.
    private static final List<String> GENERATED = List.of("api", "model", "v1");

    static Layer of(String basePackage, String packageName) {
        if (packageName.length() <= basePackage.length()) {
            return new Layer(List.of());
        }
        return new Layer(
                Arrays.asList(packageName.substring(basePackage.length() + 1).split("\\.")));
    }

    boolean isGenerated() {
        return !segments.isEmpty() && GENERATED.contains(segments.getFirst());
    }

    boolean isDomain() {
        return startsWith("domain");
    }

    boolean isCore() {
        return isDomain() || startsWith("application");
    }

    boolean isInboundPort() {
        return startsWith("application", "port", "in");
    }

    boolean isOutboundPort() {
        return startsWith("application", "port", "out");
    }

    boolean isSeed() {
        return startsWith("adapter", "in", "seed");
    }

    boolean isInbound() {
        return startsWith("adapter", "in") && segments.size() > 2;
    }

    String channel() {
        return segments.get(2);
    }

    boolean isOutbox() {
        return segments.equals(List.of("adapter", "out", "outbox"));
    }

    /** The service an outbound adapter calls, when it does so as the client of its gRPC contract. */
    Optional<String> calledService() {
        return isOutboundAdapter() && technology().equals("grpc") ? Optional.of(segments.get(2)) : Optional.empty();
    }

    boolean isOutboundAdapter() {
        return startsWith("adapter", "out") && segments.size() == 4;
    }

    String technology() {
        return segments.get(3);
    }

    private boolean startsWith(String... first) {
        return segments.size() >= first.length
                && segments.subList(0, first.length).equals(List.of(first));
    }
}
