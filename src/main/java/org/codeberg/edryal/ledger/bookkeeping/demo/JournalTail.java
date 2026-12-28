package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.demo.JournalFeedRepository.EntryKey;

/**
 * Follows the journal like {@code tail -f} follows a file: each call returns the entries that are new since the last
 * one. For one reader and one thread.
 *
 * <p>Entries don't become visible in the order of their {@code postedAt}. The time is taken before the entry waits for
 * the balance locks, so an entry can commit after one with a later time. Asking only for "later than the last one I
 * saw" would miss it. So every call looks back over the last {@link #LOOK_BACK} and skips the entries it already
 * returned.
 */
class JournalTail {

    /** An entry whose transaction takes longer than this to commit can be missed. */
    static final Duration LOOK_BACK = Duration.ofSeconds(10);

    private final JournalFeedRepository repository;
    private final Instant since;
    private Instant latest;
    /** What was already returned and could still come up again. */
    private final Map<UUID, Instant> returned = new HashMap<>();

    /** @param since entries posted before this are never returned */
    JournalTail(JournalFeedRepository repository, Instant since) {
        this.repository = repository;
        this.since = since;
        this.latest = since;
    }

    /** The entries that are new since the last call, oldest first. The first call returns everything so far. */
    List<FeedEntry> next() {
        Instant from = windowStart();
        List<EntryKey> unseen = repository.findKeys(from)
                .stream()
                .filter(key -> !returned.containsKey(key.id()))
                .toList();
        if (unseen.isEmpty()) {
            return List.of();
        }

        List<FeedEntry> entries = repository.findEntries(unseen.stream().map(EntryKey::id).toList());
        for (EntryKey key : unseen) {
            returned.put(key.id(), key.postedAt());
            if (key.postedAt().isAfter(latest)) {
                latest = key.postedAt();
            }
        }
        Instant nextFrom = windowStart();
        returned.values().removeIf(postedAt -> postedAt.isBefore(nextFrom));
        return entries;
    }

    private Instant windowStart() {
        Instant from = latest.minus(LOOK_BACK);
        return from.isAfter(since) ? from : since;
    }
}
