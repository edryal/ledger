package org.codeberg.edryal.ledger.merchants;

/** Thrown when a request needs a merchant but has no valid API key. Answered with {@code 401}. */
public class UnauthenticatedException extends RuntimeException {

    UnauthenticatedException() {
        super("a valid merchant API key is required: Authorization: Bearer sk_test_...");
    }
}
