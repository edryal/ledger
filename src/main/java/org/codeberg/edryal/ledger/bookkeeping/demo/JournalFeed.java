package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Demo only: sends journal entries to browsers as they are committed, with Server-Sent Events (one long HTTP response
 * that the server keeps writing to).
 *
 * <p>Each browser gets a virtual thread that follows the journal. A thread that mostly sleeps costs almost nothing,
 * and the history and the live entries come from the same query, so there is no gap between them.
 */
@Component
@Profile("demo")
class JournalFeed {

    private static final Logger log = LoggerFactory.getLogger(JournalFeed.class);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(100);
    /** Writing is the only way to notice that a browser went away, so something is written at least this often. */
    private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(2);
    private static final long NO_TIMEOUT = 0;

    private final JournalFeedRepository repository;
    /** One latch per open stream. Counting it down ends the stream. */
    private final Set<CountDownLatch> streams = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;

    JournalFeed(JournalFeedRepository repository) {
        this.repository = repository;
    }

    /**
     * Sends a {@code history} event with every entry since then, and after that {@code entries} events with new ones.
     */
    SseEmitter open(Instant since) {
        var emitter = new SseEmitter(NO_TIMEOUT);
        var closed = new CountDownLatch(1);
        emitter.onCompletion(closed::countDown);
        emitter.onError(error -> closed.countDown());

        streams.add(closed);
        Thread.ofVirtual().name("demo-journal-feed").start(() -> {
            try {
                follow(emitter, new JournalTail(repository, since), closed);
            } finally {
                streams.remove(closed);
            }
        });
        return emitter;
    }

    private void follow(SseEmitter emitter, JournalTail tail, CountDownLatch closed) {
        try {
            send(emitter, "history", tail.next());
            Instant lastSent = Instant.now();
            while (!stopping && !closed.await(POLL_INTERVAL.toMillis(), TimeUnit.MILLISECONDS)) {
                List<FeedEntry> entries = tail.next();
                if (!entries.isEmpty()) {
                    send(emitter, "entries", entries);
                    lastSent = Instant.now();
                } else if (lastSent.plus(HEARTBEAT_INTERVAL).isBefore(Instant.now())) {
                    emitter.send(SseEmitter.event().comment("still here"));
                    lastSent = Instant.now();
                }
            }
            emitter.complete();
        } catch (IOException | IllegalStateException e) {
            log.debug("a browser left the journal feed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            // The browser reconnects by itself and gets the history again.
            log.warn("the journal feed failed", e);
            emitter.complete();
        }
    }

    private static void send(SseEmitter emitter, String name, List<FeedEntry> entries) throws IOException {
        emitter.send(SseEmitter.event().name(name).data(entries, MediaType.APPLICATION_JSON));
    }

    /** A stream never ends on its own, and a graceful shutdown would wait 30 seconds for it. */
    @EventListener(ContextClosedEvent.class)
    void stop() {
        stopping = true;
        streams.forEach(CountDownLatch::countDown);
    }

    int openStreams() {
        return streams.size();
    }
}
