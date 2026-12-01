package org.codeberg.edryal.ledger.payments;

/** Thrown when an action isn't allowed in the payment's current status, e.g. capturing a voided payment. */
class InvalidStateTransitionException extends RuntimeException {

    InvalidStateTransitionException(PaymentId id, PaymentStatus status, String action) {
        super("cannot %s payment %s, it is %s".formatted(action, id, status));
    }
}
