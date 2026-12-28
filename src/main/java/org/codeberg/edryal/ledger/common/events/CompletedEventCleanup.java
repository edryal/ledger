package org.codeberg.edryal.ledger.common.events;

import java.time.Duration;

import org.springframework.modulith.events.CompletedEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes handled events from {@code event_publication}. Spring Modulith keeps a row per event and listener after it's
 * handled, which helps when looking into a problem, but the table would grow forever. Unhandled events are kept.
 */
@Component
class CompletedEventCleanup {

    static final Duration RETENTION = Duration.ofDays(7);

    private final CompletedEventPublications completed;

    CompletedEventCleanup(CompletedEventPublications completed) {
        this.completed = completed;
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    void deleteOldEvents() {
        completed.deletePublicationsOlderThan(RETENTION);
    }
}
