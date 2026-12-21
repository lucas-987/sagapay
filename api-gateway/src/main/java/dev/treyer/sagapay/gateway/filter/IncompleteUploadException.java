package dev.treyer.sagapay.gateway.filter;

/** A call that failed while the client had not sent its whole request, with what ended it. */
class IncompleteUploadException extends RuntimeException {

    IncompleteUploadException(Throwable cause) {
        super(cause);
    }
}
