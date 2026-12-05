package org.codeberg.edryal.ledger.payments;

import java.time.Instant;

/** Thrown when capturing an authorization whose time is up, even if the expiry job hasn't run yet. */
class AuthorizationExpiredException extends RuntimeException {

    AuthorizationExpiredException(PaymentId id, Instant expiredAt) {
        super("payment %s can't be captured, its authorization expired at %s".formatted(id, expiredAt));
    }
}
