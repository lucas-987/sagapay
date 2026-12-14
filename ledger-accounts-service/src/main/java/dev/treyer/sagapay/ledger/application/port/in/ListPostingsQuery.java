package dev.treyer.sagapay.ledger.application.port.in;

import dev.treyer.sagapay.ledger.domain.PostingCursor;
import dev.treyer.sagapay.ledger.domain.PostingPage;

import java.time.Instant;
import java.util.UUID;

public interface ListPostingsQuery {

    /** Bounds the rows of one page whichever adapter calls it; the REST contract declares the same bound. */
    int LIST_POSTINGS_MAX_LIMIT = 500;

    /**
     * @throws PostingPageSizeOutOfBoundsException when {@code limit} is not between 1 and
     *     {@link #LIST_POSTINGS_MAX_LIMIT}
     */
    PostingPage listPostings(UUID accountId, Instant from, PostingCursor after, int limit);
}
