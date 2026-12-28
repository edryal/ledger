package org.codeberg.edryal.ledger.webhooks;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

/**
 * Sends due webhooks: claims a batch, sends them at the same time on virtual threads, and records each result. No
 * transaction is open while requests are on the network.
 */
@Component
class WebhookDispatcher {

    static final int BATCH_SIZE = 50;

    /** Longer than the longest attempt (5 s to connect, 10 s for the answer), so a lease never ends mid-send. */
    static final Duration LEASE = Duration.ofSeconds(30);

    private final WebhookDeliveryRepository deliveries;
    private final WebhookSender sender;

    WebhookDispatcher(WebhookDeliveryRepository deliveries, WebhookSender sender) {
        this.deliveries = deliveries;
        this.sender = sender;
    }

    /** @return how many deliveries were attempted, {@link #BATCH_SIZE} means there may be more due */
    int dispatchDue(Instant now) {
        Instant claimedAt = now.truncatedTo(ChronoUnit.MICROS);
        List<ClaimedDelivery> claimed = deliveries.claimDue(claimedAt, claimedAt.plus(LEASE), BATCH_SIZE);
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (ClaimedDelivery delivery : claimed) {
                threads.submit(() -> attempt(delivery, claimedAt));
            }
        }
        return claimed.size();
    }

    private void attempt(ClaimedDelivery delivery, Instant now) {
        Optional<String> error = sender.send(delivery, now);
        if (error.isEmpty()) {
            deliveries.recordDelivered(delivery, now);
            return;
        }

        int attempts = delivery.attempts() + 1;
        Optional<Instant> nextAttemptAt = attempts >= Backoff.MAX_ATTEMPTS
                ? Optional.empty()
                : Optional.of(now.plus(Backoff.delayAfter(attempts, ThreadLocalRandom.current().nextDouble())));
        deliveries.recordFailed(delivery, now, error.get(), nextAttemptAt.map(at -> at.truncatedTo(ChronoUnit.MICROS)));
    }
}
