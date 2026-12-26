package dev.treyer.sagapay.gateway.filter;

/** The codes the gateway answers itself, carried in the "code" field of a problem document. */
enum AppErrorCode {
    SERVICE_UNAVAILABLE,
    TOO_MANY_REQUESTS
}
