package dev.treyer.sagapay.gateway.filter;

/** The service answered with a server error, which the breaker counts and the client still receives. */
final class DownstreamServerErrorException extends RuntimeException {

    DownstreamServerErrorException() {
        super(null, null, false, false);
    }
}
