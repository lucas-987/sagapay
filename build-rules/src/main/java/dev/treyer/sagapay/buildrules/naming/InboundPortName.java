package dev.treyer.sagapay.buildrules.naming;

import java.util.Optional;

/** What the name of an inbound port says: the action it offers, and whether that action only reads. */
record InboundPortName(String action, boolean query) {

    private static final String USE_CASE = "UseCase";
    private static final String QUERY = "Query";

    static Optional<InboundPortName> fromTypeName(String typeName) {
        boolean query = typeName.endsWith(QUERY);
        String suffix = query ? QUERY : USE_CASE;
        return typeName.endsWith(suffix)
                ? Optional.of(new InboundPortName(typeName.substring(0, typeName.length() - suffix.length()), query))
                : Optional.empty();
    }

    String methodName() {
        return Character.toLowerCase(action.charAt(0)) + action.substring(1);
    }
}
