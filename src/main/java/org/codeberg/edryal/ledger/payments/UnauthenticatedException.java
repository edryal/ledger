package org.codeberg.edryal.ledger.payments;

/** Thrown when a request has no valid merchant API key. */
class UnauthenticatedException extends RuntimeException {

    UnauthenticatedException() {
        super("a valid merchant API key is required: Authorization: Bearer sk_test_...");
    }
}
