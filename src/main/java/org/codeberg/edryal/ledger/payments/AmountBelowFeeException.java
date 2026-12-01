package org.codeberg.edryal.ledger.payments;

import org.codeberg.edryal.ledger.common.Money;

/** Thrown when a payment amount doesn't cover the merchant's fee. */
class AmountBelowFeeException extends RuntimeException {

    AmountBelowFeeException(Money amount, Money fee) {
        super("amount %s must be more than the fee %s".formatted(amount, fee));
    }
}
