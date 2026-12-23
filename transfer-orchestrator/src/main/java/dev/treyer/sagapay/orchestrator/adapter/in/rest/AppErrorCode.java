package dev.treyer.sagapay.orchestrator.adapter.in.rest;

/** The codes the orchestrator's REST API answers, carried in the "code" field of a problem document. */
public enum AppErrorCode {
    TRANSFER_NOT_FOUND,
    TRANSFER_NOT_BLOCKED,
    VERIFICATION_EXPIRED,
    INVALID_VERIFICATION_CODE,
    IDEMPOTENCY_KEY_REUSED,
    MALFORMED_REQUEST,
    INVALID_CURSOR,
    INTERNAL_ERROR,
    RESOURCE_NOT_FOUND,
    METHOD_NOT_ALLOWED
}
