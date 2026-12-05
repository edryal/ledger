package org.codeberg.edryal.ledger.bookkeeping.demo;

/** Thrown when the demo is asked to tamper with an account it leaves alone. */
class TamperingRefusedException extends RuntimeException {

    TamperingRefusedException(String message) {
        super(message);
    }
}
