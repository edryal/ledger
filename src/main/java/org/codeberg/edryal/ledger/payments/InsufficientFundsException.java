package org.codeberg.edryal.ledger.payments;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;

/** Thrown when a merchant's balance doesn't cover a refund. Rolls back the whole request. */
class InsufficientFundsException extends RuntimeException {

    InsufficientFundsException(AccountId account, Money available, Money required) {
        super("account %s has %s available, %s required".formatted(account, available, required));
    }
}
