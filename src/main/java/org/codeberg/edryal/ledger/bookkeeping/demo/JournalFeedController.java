package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.time.Instant;

import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Demo only, see {@link JournalFeed}. Exists only with the {@code demo} profile. */
@RestController
@Profile("demo")
class JournalFeedController {

    private final JournalFeed feed;

    JournalFeedController(JournalFeed feed) {
        this.feed = feed;
    }

    @GetMapping(path = "/demo/api/ledger/journal-feed", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter follow(@RequestParam Instant since) {
        return feed.open(since);
    }
}
