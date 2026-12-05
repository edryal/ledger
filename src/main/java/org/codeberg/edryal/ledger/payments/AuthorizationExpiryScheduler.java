package org.codeberg.edryal.ledger.payments;

import java.time.Instant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs {@link AuthorizationExpiry} every minute.
 *
 * <p>Tests turn it off with {@code ledger.payments.expiry.enabled=false} and call {@link AuthorizationExpiry}
 * themselves, so a background run can never change a payment in the middle of a test.
 */
@Component
@ConditionalOnProperty(name = "ledger.payments.expiry.enabled", havingValue = "true", matchIfMissing = true)
class AuthorizationExpiryScheduler {

    private final AuthorizationExpiry expiry;

    AuthorizationExpiryScheduler(AuthorizationExpiry expiry) {
        this.expiry = expiry;
    }

    @Scheduled(
            fixedDelayString = "${ledger.payments.expiry.interval:PT1M}",
            initialDelayString = "${ledger.payments.expiry.initial-delay:PT10S}")
    void run() {
        expiry.expireDue(Instant.now());
    }
}
