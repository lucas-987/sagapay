package dev.treyer.sagapay.ledger.adapter.in.grpc;

public class MalformedRequestException extends RuntimeException {
    public MalformedRequestException(String field, String value, Throwable cause) {
        super("malformed " + field + ": " + value, cause);
    }
}
