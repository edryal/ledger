package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.Direction;
import org.codeberg.edryal.ledger.common.web.MoneyBody;

/** A journal entry as the live demo receives it, the same shape as in {@code GET /v1/journal-entries}. */
record FeedEntry(UUID id, String reference, String description, Instant postedAt, List<FeedPosting> postings) {

    record FeedPosting(UUID accountId, Direction direction, MoneyBody amount) {
    }
}
