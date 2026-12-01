package org.codeberg.edryal.ledger.payments;

/** Thrown when a payment doesn't exist, or belongs to another merchant. */
class PaymentNotFoundException extends RuntimeException {

    PaymentNotFoundException(PaymentId id) {
        super("payment not found: " + id);
    }
}
