package org.codeberg.edryal.ledger.webhooks;

import java.time.Duration;

/**
 * How long to wait before trying a failed delivery again: 30 seconds after the first failure, then twice as long
 * after each one (1 minute, 2, 4, ...). After {@link #MAX_ATTEMPTS} attempts the delivery is given up.
 *
 * <p>Each wait is moved randomly by up to 20% (jitter). Without it, every delivery that failed while a receiver was
 * down would be retried at the same moment, and could knock it over again.
 */
final class Backoff {

    static final int MAX_ATTEMPTS = 10;
    static final Duration FIRST_DELAY = Duration.ofSeconds(30);

    private Backoff() {
    }

    /**
     * @param attempts how many attempts have failed so far, 1 or more
     * @param random   a number from 0 (inclusive) to 1 (exclusive), 0.5 means no jitter
     */
    static Duration delayAfter(int attempts, double random) {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be 1 or more: " + attempts);
        }
        long base = FIRST_DELAY.toMillis() << (attempts - 1);
        double jitter = 0.8 + 0.4 * random;
        return Duration.ofMillis(Math.round(base * jitter));
    }
}
