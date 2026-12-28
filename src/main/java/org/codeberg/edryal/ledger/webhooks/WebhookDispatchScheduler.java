package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the dispatcher every second. While batches come back full it goes on right away, so a backlog is cleared
 * without waiting. {@code ledger.webhooks.dispatch.enabled=false} turns it off, tests do and call the dispatcher.
 */
@Component
@ConditionalOnProperty(name = "ledger.webhooks.dispatch.enabled", havingValue = "true", matchIfMissing = true)
class WebhookDispatchScheduler {

    private final WebhookDispatcher dispatcher;

    WebhookDispatchScheduler(WebhookDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(
            fixedDelayString = "${ledger.webhooks.dispatch.interval:PT1S}",
            initialDelayString = "${ledger.webhooks.dispatch.initial-delay:PT10S}")
    void run() {
        while (dispatcher.dispatchDue(Instant.now()) == WebhookDispatcher.BATCH_SIZE) {
            // A full batch: there may be more due.
        }
    }
}
