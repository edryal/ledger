package org.codeberg.edryal.ledger.webhooks;

enum DeliveryStatus {
    /** Waiting for its next attempt. */
    PENDING,

    /** The receiver answered with a 2xx status. */
    DELIVERED,

    /** Failed {@link Backoff#MAX_ATTEMPTS} times. Can be retried by hand. */
    DEAD,

    /** The merchant removed its endpoint before it was sent. */
    CANCELLED
}
