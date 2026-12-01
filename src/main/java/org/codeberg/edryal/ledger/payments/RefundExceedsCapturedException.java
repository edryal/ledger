package org.codeberg.edryal.ledger.payments;

import org.codeberg.edryal.ledger.common.Money;

/** Thrown when a refund would take the refunded total above the captured amount. */
class RefundExceedsCapturedException extends RuntimeException {

    RefundExceedsCapturedException(PaymentId id, Money requested, Money refundable) {
        super("payment %s has %s left to refund, %s requested".formatted(id, refundable, requested));
    }
}
