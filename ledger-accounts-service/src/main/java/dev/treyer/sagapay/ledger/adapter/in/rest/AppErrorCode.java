package dev.treyer.sagapay.ledger.adapter.in.rest;

/** The codes the ledger's REST API answers, carried in the "code" field of a problem document. */
public enum AppErrorCode {
    ACCOUNT_NOT_FOUND,
    RECIPIENT_NOT_FOUND,
    MALFORMED_REQUEST,
    INVALID_CURSOR,
    INVALID_ACCOUNT_IDS,
    INTERNAL_ERROR,
    RESOURCE_NOT_FOUND,
    METHOD_NOT_ALLOWED
}
